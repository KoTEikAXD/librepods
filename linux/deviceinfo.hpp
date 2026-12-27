#pragma once

#include <QObject>
#include <QByteArray>
#include <QSettings>
#include <QRegularExpression>
#include <optional>
#include "battery.hpp"
#include "enums.h"
#include "eardetection.hpp"

using namespace AirpodsTrayApp::Enums;

class DeviceInfo : public QObject
{
    Q_OBJECT
    Q_PROPERTY(QString batteryStatus READ batteryStatus WRITE setBatteryStatus NOTIFY batteryStatusChanged)
    Q_PROPERTY(int noiseControlMode READ noiseControlModeInt NOTIFY noiseControlModeChangedInt)
    Q_PROPERTY(QList<int> listeningModes READ listeningModes NOTIFY listeningOptionsChanged)
    Q_PROPERTY(QVariantMap playbackSettings READ playbackSettings NOTIFY playbackSettingsChanged)
    Q_PROPERTY(bool adaptiveSupported READ adaptiveSupported NOTIFY modelChanged)
    Q_PROPERTY(bool oneBudANCSupported READ oneBudANCSupported NOTIFY modelChanged)
    Q_PROPERTY(bool conversationalAwareness READ conversationalAwareness WRITE setConversationalAwareness NOTIFY conversationalAwarenessChanged)
    Q_PROPERTY(bool hearingAidEnabled READ hearingAidEnabled NOTIFY hearingAidReportChanged)
    Q_PROPERTY(bool hearingAidReported READ hearingAidReported NOTIFY hearingAidReportChanged)
    Q_PROPERTY(int adaptiveNoiseLevel READ adaptiveNoiseLevel WRITE setAdaptiveNoiseLevel NOTIFY adaptiveNoiseLevelChanged)
    Q_PROPERTY(QString deviceName READ deviceName WRITE setDeviceName NOTIFY deviceNameChanged)
    Q_PROPERTY(Battery *battery READ getBattery CONSTANT)
    Q_PROPERTY(bool oneBudANCMode READ oneBudANCMode NOTIFY oneBudANCModeChanged)
    Q_PROPERTY(AirPodsModel model READ model WRITE setModel NOTIFY modelChanged)
    Q_PROPERTY(bool adaptiveModeActive READ adaptiveModeActive NOTIFY noiseControlModeChangedInt)
    Q_PROPERTY(QString podIcon READ podIcon NOTIFY modelChanged)
    Q_PROPERTY(QString caseIcon READ caseIcon NOTIFY modelChanged)
    Q_PROPERTY(bool leftPodInEar READ isLeftPodInEar NOTIFY primaryChanged)
    Q_PROPERTY(bool rightPodInEar READ isRightPodInEar NOTIFY primaryChanged)
    Q_PROPERTY(QString bluetoothAddress READ bluetoothAddress WRITE setBluetoothAddress NOTIFY bluetoothAddressChanged)
    Q_PROPERTY(QString magicAccIRK READ magicAccIRKHex CONSTANT)
    Q_PROPERTY(QString magicAccEncKey READ magicAccEncKeyHex CONSTANT)

public:
    enum PlaybackSetting {
        PressSpeed = 0x17, HoldDuration = 0x18, SwipeDuration = 0x23, SwipeVolume = 0x25,
        PersonalizedVolume = 0x26, AllowOff = 0x34, SleepDetection = 0x35
    };
    Q_ENUM(PlaybackSetting)

    explicit DeviceInfo(QObject *parent = nullptr) : QObject(parent), m_battery(new Battery(this)), m_earDetection(new EarDetection(this)) {
        connect(getBattery(), &Battery::batteryStatusChanged, this, &DeviceInfo::updateBatteryStatus);
        connect(getBattery(), &Battery::primaryChanged, this, &DeviceInfo::primaryChanged);
        connect(getEarDetection(), &EarDetection::statusChanged, this, &DeviceInfo::primaryChanged);
    }

    QString batteryStatus() const { return m_batteryStatus; }
    void setBatteryStatus(const QString &status)
    {
        if (m_batteryStatus != status)
        {
            m_batteryStatus = status;
            emit batteryStatusChanged(status);
        }
    }

    NoiseControlMode noiseControlMode() const { return m_noiseControlMode; }
    void setNoiseControlMode(NoiseControlMode mode)
    {
        if (m_noiseControlMode != mode)
        {
            m_noiseControlMode = mode;
            emit noiseControlModeChanged(mode);
            emit noiseControlModeChangedInt(static_cast<int>(mode));
            emit listeningOptionsChanged();
        }
    }
    int noiseControlModeInt() const { return static_cast<int>(noiseControlMode()); }

    bool adaptiveSupported() const
    {
        return model() == AirPodsModel::AirPodsPro2Lightning || model() == AirPodsModel::AirPodsPro2USBC ||
               model() == AirPodsModel::AirPodsPro3 || model() == AirPodsModel::AirPods4ANC ||
               model() == AirPodsModel::AirPods5 || model() == AirPodsModel::AirPods5Wireless ||
               model() == AirPodsModel::AirPodsMax2;
    }

    bool oneBudANCSupported() const
    {
        return !isModelHeadset(model()) && (model() == AirPodsModel::AirPodsPro || adaptiveSupported());
    }

    bool newerPro() const
    {
        return model() == AirPodsModel::AirPodsPro2Lightning || model() == AirPodsModel::AirPodsPro2USBC ||
               model() == AirPodsModel::AirPodsPro3;
    }

    QList<int> listeningModes() const
    {
        if (!oneBudANCSupported() && !isModelHeadset(model())) return {};
        QList<int> modes;
        const int allowOff = m_playbackReports.value(AllowOff);
        if (allowOff == 1 || (!allowOff && (!newerPro() || noiseControlMode() == NoiseControlMode::Off)))
            modes << int(NoiseControlMode::Off);
        modes << int(NoiseControlMode::NoiseCancellation) << int(NoiseControlMode::Transparency);
        if (adaptiveSupported()) modes << int(NoiseControlMode::Adaptive);
        return modes;
    }

    QVariantMap playbackSettings() const
    {
        QVariantMap result;
        for (auto [id, value] : m_playbackReports.asKeyValueRange())
            if (supportsPlaybackSetting(id)) result.insert(QString::number(id), value);
        return result;
    }

    QByteArray playbackCommand(int id, int value) const
    {
        if (!validPlaybackValue(id, value) || !supportsPlaybackSetting(id) || !m_playbackReports.contains(id))
            return {};
        return ControlCommand::createCommand(id, value);
    }

    void applyControlReport(const QByteArray &data)
    {
        using namespace AirPodsPackets;
        if (data.size() != 11 || !data.startsWith(ControlCommand::HEADER)) return;
        if (data.startsWith(HearingAid::HEADER)) {
            setHearingAidReport(HearingAid::parseState(data));
            return;
        }
        if (data[8] || data[9] || data[10]) return;
        if (data.startsWith(NoiseControl::HEADER)) {
            if (auto mode = NoiseControl::parseMode(data)) setNoiseControlMode(*mode);
        } else if (data.startsWith(AdaptiveNoise::HEADER)) {
            const auto level = static_cast<quint8>(data[7]);
            if (level <= 100) setAdaptiveNoiseLevel(level);
        } else if (auto enabled = ConversationalAwareness::parseState(data)) {
            setConversationalAwareness(*enabled);
        } else if (auto enabled = OneBudANCMode::parseState(data)) {
            setOneBudANCMode(*enabled);
        } else {
            const int id = quint8(data[6]), value = quint8(data[7]);
            if (!validPlaybackValue(id, value) || m_playbackReports.value(id, -1) == value) return;
            m_playbackReports.insert(id, value);
            emit playbackSettingsChanged();
            if (id == AllowOff) emit listeningOptionsChanged();
        }
    }

    bool conversationalAwareness() const { return m_conversationalAwareness.value_or(false); }
    bool acceptsSpeechEvents() const { return m_conversationalAwareness.value_or(true); }
    void setConversationalAwareness(bool enabled)
    {
        if (m_conversationalAwareness != enabled)
        {
            m_conversationalAwareness = enabled;
            emit conversationalAwarenessChanged(enabled);
        }
    }

    bool hearingAidEnabled() const { return m_hearingAidEnabled.value_or(false); }
    bool hearingAidReported() const { return m_hearingAidEnabled.has_value(); }
    void setHearingAidReport(std::optional<bool> enabled)
    {
        if (m_hearingAidEnabled != enabled)
        {
            m_hearingAidEnabled = enabled;
            emit hearingAidReportChanged();
        }
    }

    int adaptiveNoiseLevel() const { return m_adaptiveNoiseLevel; }
    void setAdaptiveNoiseLevel(int level)
    {
        if (m_adaptiveNoiseLevel != level)
        {
            m_adaptiveNoiseLevel = level;
            emit adaptiveNoiseLevelChanged(level);
        }
    }

    QString deviceName() const { return m_deviceName; }
    void setDeviceName(const QString &name)
    {
        if (m_deviceName != name)
        {
            m_deviceName = name;
            emit deviceNameChanged(name);
        }
    }

    Battery *getBattery() const { return m_battery; }

    bool oneBudANCMode() const { return m_oneBudANCMode; }
    void setOneBudANCMode(bool enabled)
    {
        if (m_oneBudANCMode != enabled)
        {
            m_oneBudANCMode = enabled;
            emit oneBudANCModeChanged(enabled);
        }
    }

    AirPodsModel model() const { return m_model; }
    void setModel(AirPodsModel model)
    {
        if (m_model != model)
        {
            m_model = model;
            emit modelChanged();
            emit listeningOptionsChanged();
            emit playbackSettingsChanged();
        }
    }

    QByteArray magicAccIRK() const { return m_magicAccIRK; }
    void setMagicAccIRK(const QByteArray &irk) { m_magicAccIRK = irk; }
    QString magicAccIRKHex() const { return QString::fromUtf8(m_magicAccIRK.toHex()); }

    QByteArray magicAccEncKey() const { return m_magicAccEncKey; }
    void setMagicAccEncKey(const QByteArray &key) { m_magicAccEncKey = key; }
    QString magicAccEncKeyHex() const { return QString::fromUtf8(m_magicAccEncKey.toHex()); }

    bool applyMetadata(const QByteArray &data)
    {
        if (!data.startsWith(AirPodsPackets::Parse::METADATA) || data.size() < 11) return false;
        // The device name, model and manufacturer are the first three terminated fields.
        const auto fields = data.mid(11).split('\0');
        if (fields.size() < 4 || fields[1].isEmpty()) return false;
        // Prefer the third version string, then the first. Only recognize public build IDs.
        static const QRegularExpression build(QStringLiteral("\\A([1-9][0-9]?)[A-Z][0-9]+[a-z]?\\z"));
        int major = 0;
        for (int index : {10, 4}) {
            if (fields.size() <= index + 1) continue;
            major = build.match(QString::fromLatin1(fields[index])).captured(1).toInt();
            if (major) break;
        }
        if (m_firmwareMajor != major) {
            m_firmwareMajor = major;
            emit playbackSettingsChanged();
        }
        setDeviceName(QString::fromUtf8(fields[0]));
        setModel(parseModelNumber(QString::fromUtf8(fields[1])));
        return true;
    }

    QString bluetoothAddress() const { return m_bluetoothAddress; }
    void setBluetoothAddress(const QString &address)
    {
        if (m_bluetoothAddress != address)
        {
            m_bluetoothAddress = address;
            emit bluetoothAddressChanged(address);
        }
    }

    QString podIcon() const { return getModelIcon(model()).first; }
    QString caseIcon() const { return getModelIcon(model()).second; }
    bool isLeftPodInEar() const
    {
        const auto primary = getBattery()->getPrimaryPod();
        if (primary == Battery::Component::Left) return getEarDetection()->isPrimaryInEar();
        return primary == Battery::Component::Right && getEarDetection()->isSecondaryInEar();
    }
    bool isRightPodInEar() const
    {
        const auto primary = getBattery()->getPrimaryPod();
        if (primary == Battery::Component::Right) return getEarDetection()->isPrimaryInEar();
        return primary == Battery::Component::Left && getEarDetection()->isSecondaryInEar();
    }

    bool adaptiveModeActive() const { return noiseControlMode() == NoiseControlMode::Adaptive; }

    EarDetection *getEarDetection() const { return m_earDetection; }

    void reset()
    {
        setDeviceName("");
        setModel(AirPodsModel::Unknown);
        m_battery->reset();
        setBatteryStatus("");
        m_playbackReports.clear();
        m_firmwareMajor = 0;
        setNoiseControlMode(NoiseControlMode::Unknown);
        setOneBudANCMode(false);
        setConversationalAwareness(false);
        m_conversationalAwareness.reset();
        setAdaptiveNoiseLevel(50);
        setBluetoothAddress("");
        getEarDetection()->reset();
        setHearingAidReport(std::nullopt);
    }

    void saveToSettings(QSettings &settings)
    {
        settings.beginGroup("DeviceInfo");
        settings.setValue("deviceName", deviceName());
        settings.setValue("model", static_cast<int>(model()));
        settings.setValue("magicAccIRK", magicAccIRK());
        settings.setValue("magicAccEncKey", magicAccEncKey());
        settings.endGroup();
    }
    void loadFromSettings(const QSettings &settings)
    {
        setDeviceName(settings.value("DeviceInfo/deviceName", "").toString());
        setModel(static_cast<AirPodsModel>(settings.value("DeviceInfo/model", (int)(AirPodsModel::Unknown)).toInt()));
        setMagicAccIRK(settings.value("DeviceInfo/magicAccIRK", QByteArray()).toByteArray());
        setMagicAccEncKey(settings.value("DeviceInfo/magicAccEncKey", QByteArray()).toByteArray());
    }

    void updateBatteryStatus()
    {
        QStringList readings;
        if (m_battery->getPrimaryPod() == Battery::Component::Headset) {
            if (m_battery->isHeadsetAvailable()) readings << QString("Headset: %1%").arg(m_battery->getHeadsetLevel());
        } else {
            if (m_battery->isLeftPodAvailable()) readings << QString("Left: %1%").arg(m_battery->getLeftPodLevel());
            if (m_battery->isRightPodAvailable()) readings << QString("Right: %1%").arg(m_battery->getRightPodLevel());
            if (m_battery->isCaseAvailable()) readings << QString("Case: %1%").arg(m_battery->getCaseLevel());
        }
        setBatteryStatus(readings.join(", "));
    }

signals:
    void batteryStatusChanged(const QString &status);
    void noiseControlModeChanged(NoiseControlMode mode);
    void noiseControlModeChangedInt(int mode);
    void listeningOptionsChanged();
    void playbackSettingsChanged();
    void conversationalAwarenessChanged(bool enabled);
    void hearingAidReportChanged();
    void adaptiveNoiseLevelChanged(int level);
    void deviceNameChanged(const QString &name);
    void primaryChanged();
    void oneBudANCModeChanged(bool enabled);
    void modelChanged();
    void bluetoothAddressChanged(const QString &address);

private:
    QString m_batteryStatus;
    NoiseControlMode m_noiseControlMode = NoiseControlMode::Unknown;
    static bool validPlaybackValue(int id, int value)
    {
        switch (id) {
        case PressSpeed: case HoldDuration: case SwipeDuration: return value >= 0 && value <= 2;
        case SwipeVolume: case PersonalizedVolume: case AllowOff: case SleepDetection: return value == 1 || value == 2;
        default: return false;
        }
    }

    bool supportsPlaybackSetting(int id) const
    {
        switch (id) {
        case PressSpeed: case HoldDuration:
            return model() == AirPodsModel::AirPods3 || model() == AirPodsModel::AirPods4 || oneBudANCSupported();
        case SwipeVolume: case SwipeDuration: return newerPro() || model() == AirPodsModel::AirPods5Wireless;
        case SleepDetection: return m_firmwareMajor >= 8 && (model() == AirPodsModel::AirPods4 || adaptiveSupported());
        case PersonalizedVolume: return model() == AirPodsModel::AirPods4 || adaptiveSupported();
        case AllowOff: return newerPro();
        default: return false;
        }
    }

    QHash<int, int> m_playbackReports;
    int m_firmwareMajor = 0;
    std::optional<bool> m_conversationalAwareness;
    std::optional<bool> m_hearingAidEnabled;
    int m_adaptiveNoiseLevel = 50;
    QString m_deviceName;
    Battery *m_battery;
    QByteArray m_magicAccIRK;
    QByteArray m_magicAccEncKey;
    bool m_oneBudANCMode = false;
    AirPodsModel m_model = AirPodsModel::Unknown;
    QString m_bluetoothAddress;
    EarDetection *m_earDetection;
};
