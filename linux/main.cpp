#include <QSettings>
#include "instance.hpp"
#include "commands.hpp"
#include <QApplication>
#include <QQmlApplicationEngine>
#include <QQmlContext>
#include <QBluetoothSocket>
#include <QQuickWindow>
#include <QLoggingCategory>
#include <QTimer>
#include <QTranslator>
#include <QDir>
#include <QStandardPaths>

#include "airpods_packets.h"
#include "logger.h"
#include "media/mediacontroller.h"
#include "trayiconmanager.h"
#include "enums.h"
#include "battery.hpp"
#include "BluetoothMonitor.h"
#include "autostartmanager.hpp"
#include "deviceinfo.hpp"
#include "ble/blemanager.h"
#include "ble/bleutils.h"
#include "QRCodeImageProvider.hpp"
#include "systemsleepmonitor.hpp"

using namespace AirpodsTrayApp::Enums;

Q_LOGGING_CATEGORY(librepods, "librepods")

class AirPodsTrayApp : public QObject {
    Q_OBJECT
    Q_PROPERTY(bool airpodsConnected READ areAirpodsConnected NOTIFY airPodsStatusChanged)
    Q_PROPERTY(int earDetectionBehavior READ earDetectionBehavior WRITE setEarDetectionBehavior NOTIFY earDetectionBehaviorChanged)
    Q_PROPERTY(AutoStartManager *autoStartManager READ autoStartManager CONSTANT)
    Q_PROPERTY(bool notificationsEnabled READ notificationsEnabled WRITE setNotificationsEnabled NOTIFY notificationsEnabledChanged)
    Q_PROPERTY(int retryAttempts READ retryAttempts WRITE setRetryAttempts NOTIFY retryAttemptsChanged)
    Q_PROPERTY(bool hideOnStart READ hideOnStart CONSTANT)
    Q_PROPERTY(DeviceInfo *deviceInfo READ deviceInfo CONSTANT)

public:
    AirPodsTrayApp(bool debugMode, bool hideOnStart, QQmlApplicationEngine *parent = nullptr)
        : QObject(parent), debugMode(debugMode), m_settings(new QSettings("AirPodsTrayApp", "AirPodsTrayApp"))
        , m_autoStartManager(new AutoStartManager(this)), m_hideOnStart(hideOnStart), parent(parent)
        , m_deviceInfo(new DeviceInfo(this)), m_bleManager(new BleManager(this))
        , m_systemSleepMonitor(new SystemSleepMonitor(this))
    {
        QLoggingCategory::setFilterRules(QString("librepods.debug=%1").arg(debugMode ? "true" : "false"));
        LOG_INFO("Initializing LibrePods");

        // Initialize tray icon and connect signals
        trayManager = new TrayIconManager(this);
        trayManager->setNotificationsEnabled(loadNotificationsEnabled());
        connect(trayManager, &TrayIconManager::trayClicked, this, &AirPodsTrayApp::onTrayIconActivated);
        connect(trayManager, &TrayIconManager::openApp, this, &AirPodsTrayApp::onOpenApp);
        connect(trayManager, &TrayIconManager::openSettings, this, &AirPodsTrayApp::onOpenSettings);
        connect(trayManager, &TrayIconManager::noiseControlChanged, this, &AirPodsTrayApp::setNoiseControlMode);
        connect(trayManager, &TrayIconManager::conversationalAwarenessToggled, this, &AirPodsTrayApp::setConversationalAwareness);
        connect(m_deviceInfo, &DeviceInfo::batteryStatusChanged, this, [this](const QString &status) {
            trayManager->updateBatteryStatus(status, m_deviceInfo->getBattery()->trayLevel());
        });
        connect(m_deviceInfo, &DeviceInfo::noiseControlModeChanged, trayManager, &TrayIconManager::updateNoiseControlState);
        const auto refreshOptions = [this] {
            trayManager->updateListeningOptions(areAirpodsConnected() ? m_deviceInfo->listeningModes() : QList<int>{});
        };
        connect(m_deviceInfo, &DeviceInfo::listeningOptionsChanged, this, refreshOptions);
        connect(this, &AirPodsTrayApp::airPodsStatusChanged, this, refreshOptions);
        connect(m_deviceInfo, &DeviceInfo::conversationalAwarenessChanged, trayManager, &TrayIconManager::updateConversationalAwareness);
        connect(trayManager, &TrayIconManager::notificationsEnabledChanged, this, &AirPodsTrayApp::saveNotificationsEnabled);
        connect(trayManager, &TrayIconManager::notificationsEnabledChanged, this, &AirPodsTrayApp::notificationsEnabledChanged);

        // Initialize MediaController and connect signals
        mediaController = new MediaController(this);
        m_profileActivation.setSingleShot(true);
        connect(&m_profileActivation, &QTimer::timeout, this, [this] {
            if (m_socketAddress.isNull()) return;
            mediaController->setConnectedDeviceMacAddress(m_socketAddress.toString().replace(":", "_"));
            mediaController->activateA2dpProfile();
        });
        connect(m_deviceInfo, &DeviceInfo::conversationalAwarenessChanged, mediaController, [this](bool enabled) {
            if (!enabled) mediaController->endConversation();
        });

        monitor = new BluetoothMonitor(this);
        connect(monitor, &BluetoothMonitor::deviceConnected, this, &AirPodsTrayApp::bluezDeviceConnected);
        connect(monitor, &BluetoothMonitor::deviceDisconnected, this, &AirPodsTrayApp::bluezDeviceDisconnected);

        connect(m_bleManager, &BleManager::deviceFound, this, &AirPodsTrayApp::bleDeviceFound);
        connect(m_deviceInfo->getBattery(), &Battery::primaryChanged, this, &AirPodsTrayApp::primaryChanged);
        connect(m_systemSleepMonitor, &SystemSleepMonitor::systemGoingToSleep, this, &AirPodsTrayApp::onSystemGoingToSleep);
        connect(m_systemSleepMonitor, &SystemSleepMonitor::systemWakingUp, this, &AirPodsTrayApp::onSystemWakingUp);

        // Load settings
        setEarDetectionBehavior(loadEarDetectionSettings());
        setRetryAttempts(loadRetryAttempts());

        m_deviceInfo->loadFromSettings(*m_settings);
        monitor->checkAlreadyConnectedDevices();
        if (m_socketAddress.isNull()) m_bleManager->startScan();
        LOG_INFO("AirPodsTrayApp initialized");
    }

    ~AirPodsTrayApp() {
        saveEarDetectionSettings();

        delete socket;
    }

    QBluetoothSocket *connectedSocket() const {
        return m_service.ready() && socket && socket->isOpen() &&
               socket->state() == QBluetoothSocket::SocketState::ConnectedState ? socket : nullptr;
    }
    bool areAirpodsConnected() const { return connectedSocket() != nullptr; }
    int earDetectionBehavior() const { return mediaController->getEarDetectionBehavior(); }
    AutoStartManager *autoStartManager() const { return m_autoStartManager; }
    bool notificationsEnabled() const { return trayManager->notificationsEnabled(); }
    void setNotificationsEnabled(bool enabled) { trayManager->setNotificationsEnabled(enabled); }
    int retryAttempts() const { return m_retryAttempts; }
    bool hideOnStart() const { return m_hideOnStart; }
    DeviceInfo *deviceInfo() const { return m_deviceInfo; }

private:
    bool debugMode;

    QQmlApplicationEngine *parent = nullptr;

public slots:
    void connectToDevice(const QString &address) {
        LOG_INFO("Connecting to device with address: " << address);
        QBluetoothAddress btAddress(address);
        QBluetoothDeviceInfo device(btAddress, "", 0);
        connectToDevice(device);
    }

    void setNoiseControlMode(NoiseControlMode mode)
    {
        // A tray click checks the action immediately. Show the reported mode until it changes.
        trayManager->updateNoiseControlState(m_deviceInfo->noiseControlMode());
        if (!m_deviceInfo->listeningModes().contains(int(mode))) return;
        LOG_INFO("Setting noise control mode to: " << mode);
        QByteArray packet = AirPodsPackets::NoiseControl::getPacketForMode(mode);
        writePacketToSocket(packet, "Noise control mode packet written: ");
    }
    void setNoiseControlModeInt(int mode)
    {
        if (mode < 0 || mode > static_cast<int>(NoiseControlMode::Adaptive))
        {
            LOG_ERROR("Invalid noise control mode: " << mode);
            return;
        }
        setNoiseControlMode(static_cast<NoiseControlMode>(mode));
    }

    void setConversationalAwareness(bool enabled)
    {
        if (!m_deviceInfo->adaptiveSupported()) return;
        LOG_INFO("Setting conversational awareness to: " << (enabled ? "enabled" : "disabled"));
        QByteArray packet = enabled ? AirPodsPackets::ConversationalAwareness::ENABLED
                                    : AirPodsPackets::ConversationalAwareness::DISABLED;

        if (writePacketToSocket(packet, "Conversational awareness packet written: "))
            m_deviceInfo->setConversationalAwareness(enabled);
        else
            trayManager->updateConversationalAwareness(m_deviceInfo->conversationalAwareness());
    }

    void setPlaybackSetting(int id, int value)
    {
        const auto packet = m_deviceInfo->playbackCommand(id, value);
        if (!packet.isEmpty()) writePacketToSocket(packet, "Playback setting requested: ");
    }

    void setOneBudANCMode(bool enabled)
    {
        if (!m_deviceInfo->oneBudANCSupported()) return;
        if (m_deviceInfo->oneBudANCMode() == enabled)
        {
            LOG_INFO("One Bud ANC mode is already " << (enabled ? "enabled" : "disabled"));
            return;
        }

        LOG_INFO("Setting One Bud ANC mode to: " << (enabled ? "enabled" : "disabled"));
        QByteArray packet = enabled ? AirPodsPackets::OneBudANCMode::ENABLED
                                    : AirPodsPackets::OneBudANCMode::DISABLED;

        if (writePacketToSocket(packet, "One Bud ANC mode packet written: "))
        {
            m_deviceInfo->setOneBudANCMode(enabled);
        }
        else
        {
            LOG_ERROR("Failed to send One Bud ANC mode command");
        }
    }

    void setRetryAttempts(int attempts)
    {
        if (m_retryAttempts != attempts)
        {
            LOG_DEBUG("Setting retry attempts to: " << attempts);
            m_retryAttempts = attempts;
            emit retryAttemptsChanged(attempts);
            saveRetryAttempts(attempts);
        }
    }

    void initiateMagicPairing()
    {
        if (!socket || !socket->isOpen())
        {
            LOG_ERROR("Socket nicht offen, Magic Pairing kann nicht gestartet werden");
            return;
        }

        writePacketToSocket(AirPodsPackets::MagicPairing::REQUEST_MAGIC_CLOUD_KEYS, "Magic Pairing packet written: ");
    }

    void setAdaptiveNoiseLevel(int level)
    {
        level = qBound(0, level, 100);
        if (m_deviceInfo->adaptiveSupported() && m_deviceInfo->adaptiveModeActive() &&
            m_deviceInfo->adaptiveNoiseLevel() != level)
        {
            QByteArray packet = AirPodsPackets::AdaptiveNoise::getPacket(level);
            if (writePacketToSocket(packet, "Adaptive noise level packet written: "))
                m_deviceInfo->setAdaptiveNoiseLevel(level);
        }
    }

    void renameAirPods(const QString &newName)
    {
        if (newName.isEmpty())
        {
            LOG_WARN("Cannot set empty name");
            return;
        }
        if (newName.size() > 32)
        {
            LOG_WARN("Name is too long, must be 32 characters or less");
            return;
        }
        if (newName == m_deviceInfo->deviceName())
        {
            LOG_INFO("Name is already set to: " << newName);
            return;
        }

        QByteArray packet = AirPodsPackets::Rename::getPacket(newName);
        if (writePacketToSocket(packet, "Rename packet written: "))
        {
            LOG_INFO("Sent rename command for new name: " << newName);
            m_deviceInfo->setDeviceName(newName);
        }
        else
        {
            LOG_ERROR("Failed to send rename command");
        }
    }

    void setEarDetectionBehavior(int behavior)
    {
        if (behavior == earDetectionBehavior())
        {
            LOG_INFO("Ear detection behavior is already set to: " << behavior);
            return;
        }

        mediaController->setEarDetectionBehavior(static_cast<MediaController::EarDetectionBehavior>(behavior));
        saveEarDetectionSettings();
        emit earDetectionBehaviorChanged(behavior);
    }

    bool writePacketToSocket(const QByteArray &packet, const QString &logMessage)
    {
        if (LocalCommands::queuePacket(connectedSocket(), packet))
        {
            LOG_DEBUG(logMessage << packet.toHex());
            return true;
        }
        else
        {
            LOG_ERROR("Could not queue the complete AirPods command");
            return false;
        }
    }

    int loadEarDetectionSettings() { return m_settings->value("earDetection/setting", MediaController::EarDetectionBehavior::PauseWhenOneRemoved).toInt(); }
    void saveEarDetectionSettings() { m_settings->setValue("earDetection/setting", mediaController->getEarDetectionBehavior()); }

    bool loadNotificationsEnabled() const { return m_settings->value("notifications/enabled", true).toBool(); }
    void saveNotificationsEnabled(bool enabled) { m_settings->setValue("notifications/enabled", enabled); }

    int loadRetryAttempts() const { return m_settings->value("bluetooth/retryAttempts", 3).toInt(); }
    void saveRetryAttempts(int attempts) { m_settings->setValue("bluetooth/retryAttempts", attempts); }

    void onSystemGoingToSleep()
    {
        if (m_bleManager->isScanning())
        {
            LOG_INFO("Stopping BLE scan before going to sleep");
            m_bleManager->stopScan();
        }
    }
    void onSystemWakingUp()
    {
        LOG_INFO("System is waking up, checking Bluetooth connections");
        monitor->checkAlreadyConnectedDevices();
        if (m_socketAddress.isNull()) m_bleManager->startScan();
        if (areAirpodsConnected()) m_profileActivation.start(1000);
    }

private slots:
    void onTrayIconActivated()
    {
        QQuickWindow *window = qobject_cast<QQuickWindow *>(
            parent->rootObjects().value(0));
        if (window)
        {
            window->show();
            window->raise();
            window->requestActivate();
        }
    }

    void onOpenApp() { reopen("app"); }
    void onOpenSettings() { reopen("settings"); }

private:
    void clearControlSession() {
        m_service = {};
        m_profileActivation.stop();
        mediaController->setConnectedDeviceMacAddress({});
        m_deviceInfo->reset();
        emit airPodsStatusChanged();
        trayManager->resetTrayIcon();
    }

    void closeControlService(bool reply) {
        ++m_connectionAttempt; // Invalidate queued reports, retries and notification requests.
        auto *retired = socket;
        socket = nullptr;
        if (reply && !LocalCommands::queuePacket(retired, AirPodsPackets::Connection::CLOSE_RESPONSE))
            LOG_WARN("Could not queue the settings disconnect response");
        // Allow the one response to drain without keeping a stalled socket alive.
        connect(retired, &QBluetoothSocket::disconnected, retired, &QObject::deleteLater);
        QTimer::singleShot(250, retired, &QObject::deleteLater);
        retired->disconnectFromService();
        clearControlSession();
    }

    void bluezDeviceConnected(const QString &address, const QString &name)
    {
        QBluetoothDeviceInfo device(QBluetoothAddress(address), name, 0);
        connectToDevice(device);

        // A control socket retry does not replace the BlueZ audio connection.
        m_profileActivation.start(2000);
    }

    void onDeviceDisconnected(const QBluetoothAddress &address)
    {
        LOG_INFO("Device disconnected: " << address.toString());
        if (!m_socketAddress.isNull() && address != m_socketAddress) return;
        ++m_connectionAttempt;
        m_socketAddress = QBluetoothAddress();
        if (socket)
        {
            LOG_WARN("Socket is still open, closing it");
            auto *previous = socket;
            socket = nullptr;
            previous->close();
            previous->deleteLater();
        }
        clearControlSession();
        m_bleManager->startScan();

        // Show system notification
        trayManager->showNotification(
            tr("AirPods Disconnected"),
            tr("Your AirPods have been disconnected"));
    }

    void bluezDeviceDisconnected(const QString &address, const QString &name)
    {
        if (QBluetoothAddress(address) == m_socketAddress)
        {
            onDeviceDisconnected(QBluetoothAddress(address));
        } else {
            LOG_WARN("Disconnected device does not match connected device");
        }
    }

    void connectToDevice(const QBluetoothDeviceInfo &device, int retryCount = 0)
    {
        using State = QBluetoothSocket::SocketState;
        if (socket && device.address() == m_socketAddress &&
            (socket->state() == State::ConnectedState || (retryCount == 0 &&
             (socket->state() == State::ServiceLookupState || socket->state() == State::ConnectingState))))
        {
            LOG_INFO("Already connected or connecting to " << device.name());
            return;
        }

        LOG_INFO("Connecting to device: " << device.name());
        const auto attempt = ++m_connectionAttempt;
        m_connectionRetries = retryCount;
        m_receivedBattery = false;
        if (device.address() != m_socketAddress) m_bleManager->stopScan();
        clearControlSession();
        m_socketAddress = device.address();

        // Clean up any existing socket
        if (socket)
        {
            auto *previous = socket;
            socket = nullptr;
            previous->close();
            previous->deleteLater();
        }

        QBluetoothSocket *localSocket = new QBluetoothSocket(QBluetoothServiceInfo::L2capProtocol);
        socket = localSocket;

        // Connection handler
        auto handleConnection = [this, localSocket, attempt]()
        {
            if (attempt != m_connectionAttempt || socket != localSocket) return;
            m_connectionRetries = 0;
            connect(localSocket, &QBluetoothSocket::readyRead, this, [this, localSocket, attempt]() {
                if (attempt != m_connectionAttempt || socket != localSocket) return;
                const auto data = localSocket->readAll();
                using Service = AirPodsPackets::Connection::SettingsService;
                const auto action = m_service.receive(data);
                if (action == Service::Close || action == Service::ReplyAndClose) {
                    closeControlService(action == Service::ReplyAndClose);
                    return;
                }
                if (action == Service::Accepted) {
                    if (!writePacketToSocket(AirPodsPackets::Connection::SET_SPECIFIC_FEATURES, "Set specific features packet written: ")) {
                        closeControlService(false);
                        return;
                    }
                    mediaController->setConnectedDeviceMacAddress(m_socketAddress.toString().replace(":", "_"));
                    emit airPodsStatusChanged();
                    return;
                }
                if (action != Service::Report) return;
                QMetaObject::invokeMethod(this, [this, data, attempt, fresh = QDeadlineTimer(2000)]() {
                    if (attempt != m_connectionAttempt || !areAirpodsConnected()) return;
                    parseData(data, fresh);
                }, Qt::QueuedConnection);
            });
            m_service.start(QDeadlineTimer(8000));
            if (!LocalCommands::queuePacket(localSocket, AirPodsPackets::Connection::HANDSHAKE)) {
                closeControlService(false);
                return;
            }
            QTimer::singleShot(8000, Qt::PreciseTimer, this, [this, attempt] {
                if (attempt == m_connectionAttempt && socket && socket->isOpen() && !m_service.ready())
                    closeControlService(false);
            });
        };

        // Error handler with retry
        auto handleError = [this, device, localSocket, attempt](QBluetoothSocket::SocketError error)
        {
            if (attempt != m_connectionAttempt || socket != localSocket) return;
            LOG_ERROR("Socket error: " << error << ", " << localSocket->errorString());

            const int retryCount = m_connectionRetries;
            if (retryCount < m_retryAttempts)
            {
                LOG_INFO("Retrying connection (attempt " << retryCount + 1 << ")");
                QTimer::singleShot(1500, this, [this, device, attempt, retryCount]()
                {
                    if (m_connectionAttempt == attempt && !areAirpodsConnected())
                        connectToDevice(device, retryCount + 1);
                });
            }
            else
            {
                LOG_ERROR("Failed to connect after " << retryCount << " retries");
            }
        };

        connect(localSocket, &QBluetoothSocket::connected, this, handleConnection);
        connect(localSocket, &QBluetoothSocket::disconnected, this, [this, attempt] {
            if (attempt != m_connectionAttempt) return;
            clearControlSession();
        });
        connect(localSocket, QOverload<QBluetoothSocket::SocketError>::of(&QBluetoothSocket::errorOccurred),
                this, handleError);

        localSocket->connectToService(device.address(), QBluetoothUuid("74ec2172-0bad-4d01-8f77-997b2be0722a"));
        m_deviceInfo->setBluetoothAddress(device.address().toString());
    }

    void parseData(const QByteArray &data, QDeadlineTimer fresh)
    {
        LOG_DEBUG("Received AirPods packet, bytes: " << data.size());

        if (data.startsWith(AirPodsPackets::Parse::FEATURES_ACK))
        {
            writePacketToSocket(AirPodsPackets::Connection::REQUEST_NOTIFICATIONS, "Request notifications packet written: ");

            QTimer::singleShot(2000, this, [this, attempt = m_connectionAttempt]() {
                if (attempt == m_connectionAttempt && !m_receivedBattery) {
                    writePacketToSocket(AirPodsPackets::Connection::REQUEST_NOTIFICATIONS, "Request notifications packet written: ");
                }
            });
        }
        // Magic Cloud Keys Response
        else if (data.startsWith(AirPodsPackets::MagicPairing::MAGIC_CLOUD_KEYS_HEADER))
        {
            const auto keys = AirPodsPackets::MagicPairing::parseMagicCloudKeysPacket(data);
            if (!keys) return;
            m_deviceInfo->setMagicAccIRK(keys->magicAccIRK);
            m_deviceInfo->setMagicAccEncKey(keys->magicAccEncKey);
            m_deviceInfo->saveToSettings(*m_settings);
        }
        else if (data.startsWith(ControlCommand::HEADER))
        {
            m_deviceInfo->applyControlReport(data);
        }
        // Ear Detection
        else if (m_deviceInfo->getEarDetection()->parseData(data))
        {
            if (earDetectionBehavior() != MediaController::Disabled &&
                !m_deviceInfo->getEarDetection()->oneOrMorePodsInEar())
                m_profileActivation.stop();
            mediaController->handleEarDetection(m_deviceInfo->getEarDetection());
        }
        // Battery Status
        else if (m_deviceInfo->getBattery()->parsePacket(data))
        {
            m_receivedBattery = true;
            LOG_INFO("Battery status: " << m_deviceInfo->batteryStatus());
        }
        // Conversational Awareness Data
        else if (data.size() == 10 && data.startsWith(AirPodsPackets::ConversationalAwareness::DATA_HEADER))
        {
            LOG_INFO("Received conversational awareness data");
            if (m_deviceInfo->acceptsSpeechEvents())
                mediaController->handleConversationalAwareness(data, fresh);
        }
        else if (m_deviceInfo->applyMetadata(data))
        {
            initiateMagicPairing();
            mediaController->setConnectedDeviceMacAddress(m_deviceInfo->bluetoothAddress().replace(":", "_"));
            if (m_deviceInfo->getEarDetection()->oneOrMorePodsInEar()) // AirPods get added as output device only after this
            {
                mediaController->activateA2dpProfile();
            }
        }
        else
        {
            LOG_DEBUG("Unrecognized AirPods packet");
        }
    }

    void bleDeviceFound(const BleInfo &device)
    {
        if (m_socketAddress.isNull() && BLEUtils::isValidIrkRpa(m_deviceInfo->magicAccIRK(), device.address)) {
            const auto payload = BLEUtils::decryptLastBytes(device.encryptedPayload, m_deviceInfo->magicAccEncKey());
            if (!m_deviceInfo->getBattery()->parseEncryptedPacket(payload, device.primaryLeft, device.reportsCase,
                                                                 isModelHeadset(device.modelName))) return;
            m_deviceInfo->setModel(device.modelName);
            m_deviceInfo->getEarDetection()->overrideEarDetectionStatus(device.isPrimaryInEar, device.isSecondaryInEar);
        }
    }

public:
    bool loadMainModule() {
        if (parent->rootObjects().isEmpty())
            parent->load(QUrl(QStringLiteral("qrc:/linux/Main.qml")));
        return !parent->rootObjects().isEmpty();
    }

    void reopen(const QString &page) {
        if (loadMainModule())
            QMetaObject::invokeMethod(parent->rootObjects().first(), "reopen", Q_ARG(QVariant, QVariant(page)));
    }

signals:
    void noiseControlModeChanged(NoiseControlMode mode);
    void earDetectionStatusChanged(const QString &status);
    void batteryStatusChanged(const QString &status);
    void conversationalAwarenessChanged(bool enabled);
    void adaptiveNoiseLevelChanged(int level);
    void deviceNameChanged(const QString &name);
    void modelChanged();
    void primaryChanged();
    void airPodsStatusChanged();
    void earDetectionBehaviorChanged(int behavior);
    void notificationsEnabledChanged(bool enabled);
    void retryAttemptsChanged(int attempts);
    void oneBudANCModeChanged(bool enabled);

private:
    QBluetoothSocket *socket = nullptr;
    AirPodsPackets::Connection::SettingsService m_service;
    QBluetoothAddress m_socketAddress;
    QTimer m_profileActivation;
    quint64 m_connectionAttempt = 0;
    int m_connectionRetries = 0;
    bool m_receivedBattery = false;
    MediaController* mediaController;
    TrayIconManager *trayManager;
    BluetoothMonitor *monitor;
    QSettings *m_settings;
    AutoStartManager *m_autoStartManager;
    int m_retryAttempts = 3;
    bool m_hideOnStart = false;
    DeviceInfo *m_deviceInfo;
    BleManager *m_bleManager;
    SystemSleepMonitor *m_systemSleepMonitor = nullptr;
};

int main(int argc, char *argv[]) {
    QApplication app(argc, argv);

    // Load translations
    QTranslator *translator = new QTranslator(&app);
    QString locale = QLocale::system().name();

    // Try to load translation from various locations
    QStringList translationPaths = {
        QCoreApplication::applicationDirPath() + "/translations",
        QStandardPaths::writableLocation(QStandardPaths::GenericDataLocation) + "/librepods/translations",
        "/usr/share/librepods/translations",
        "/usr/local/share/librepods/translations"
    };

    for (const QString &path : translationPaths) {
        if (translator->load("librepods_" + locale, path)) {
            app.installTranslator(translator);
            break;
        }
    }

    QLocalServer server;
    if (!startOrReopen(server, QDir::temp().filePath("app_server"))) {
        LOG_ERROR("Unable to start LibrePods or reopen the active window");
        return 1;
    }
    if (!server.isListening()) return 0;

    app.setDesktopFileName("me.kavishdevar.librepods");
    app.setQuitOnLastWindowClosed(false);

    bool debugMode = false;
    bool hideOnStart = false;
    for (int i = 1; i < argc; ++i) {
        if (QString(argv[i]) == "--debug")
            debugMode = true;

        if (QString(argv[i]) == "--hide")
            hideOnStart = true;
    }

    QQmlApplicationEngine engine;
    qmlRegisterType<Battery>("me.kavishdevar.Battery", 1, 0, "Battery");
    qmlRegisterType<DeviceInfo>("me.kavishdevar.DeviceInfo", 1, 0, "DeviceInfo");
    AirPodsTrayApp *trayApp = new AirPodsTrayApp(debugMode, hideOnStart, &engine);
    engine.rootContext()->setContextProperty("airPodsTrayApp", trayApp);

    engine.addImageProvider("qrcode", new QRCodeImageProvider());
    if (!trayApp->loadMainModule()) return 1;

    LocalCommands::serve(server, trayApp, [trayApp] { trayApp->reopen("app"); },
                         [trayApp] { return trayApp->connectedSocket(); },
                         [trayApp] { return trayApp->deviceInfo()->listeningModes(); });
    return app.exec();
}

#include "main.moc"
