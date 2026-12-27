#include "deviceinfo.hpp"
#include "ble/proximity.hpp"
#include <QMetaProperty>
#include <QTemporaryDir>

Q_LOGGING_CATEGORY(librepods, "librepods")

static void checkSettingsService()
{
    using Service = AirPodsPackets::Connection::SettingsService;
    if (AirPodsPackets::Connection::REQUEST_NOTIFICATIONS != QByteArray::fromHex("040004000f00ffffffff"))
        qFatal("Notification request requires a four-byte mask");
    const auto accepted = QByteArray::fromHex("01000400000001000200") + QByteArray(8, 1);
    const auto close = QByteArray::fromHex("02000400f1ff");
    const auto report = AirPodsPackets::NoiseControl::ADAPTIVE;
    for (int version : {2, 3}) {
        Service service;
        service.start(QDeadlineTimer(8000));
        auto response = accepted;
        response[8] = version;
        if (service.ready() || service.receive(report) != Service::Ignore ||
            service.receive(response) != Service::Accepted || !service.ready() ||
            service.receive(response) != Service::Ignore || service.receive(report) != Service::Report)
            qFatal("Only a supported service acceptance may start settings");
        for (const auto &invalid : {close.chopped(1), close + char(0), QByteArray::fromHex("020005000000")})
            if (service.receive(invalid) != Service::Ignore || !service.ready())
                qFatal("Unrelated close retired this session");
        if (service.receive(close) != Service::ReplyAndClose || service.ready() ||
            AirPodsPackets::Connection::CLOSE_RESPONSE != QByteArray::fromHex("030004000000") ||
            service.receive(close) != Service::Ignore || service.receive(report) != Service::Ignore ||
            service.receive(response) != Service::Ignore)
            qFatal("Peer close must retire settings immediately with exactly one fixed response");
    }
    for (int index : {4, 5, 6, 7, 8, 9}) {
        Service service;
        service.start(QDeadlineTimer(8000));
        auto bad = accepted;
        bad[index] = 4;
        if (service.receive(bad) != Service::Close || service.receive(accepted) != Service::Ignore)
            qFatal("Rejected service became ready");
    }
    for (const auto &bad : {close, accepted.chopped(1), accepted + char(0), accepted}) {
        Service service;
        service.start(QDeadlineTimer(bad == accepted ? 0 : 8000));
        if (service.receive(bad) != Service::Close || service.ready() || service.receive(close) != Service::Ignore)
            qFatal("Early close, malformed or late handshake must retire without a reply");
    }
}

static void checkPlaybackSettings()
{
    DeviceInfo info;
    const auto metadata = AirPodsPackets::Parse::METADATA + QByteArray(5, 0) +
        QByteArrayLiteral("Pods\0A3064\0Apple\0x\09B47\0");
    for (int id : {0x17, 0x18, 0x23, 0x25, 0x26, 0x34, 0x35}) {
        info.reset();
        const auto key = QString::number(id);
        const int low = id <= 0x23 ? 0 : 1;
        if (!info.playbackSettings().isEmpty() || !info.playbackCommand(id, 1).isEmpty())
            qFatal("New session retained a playback report");
        const auto report = ControlCommand::createCommand(id, low);
        info.applyControlReport(report);
        if (!info.playbackSettings().isEmpty() || !info.playbackCommand(id, 1).isEmpty())
            qFatal("Unknown model exposed playback controls");
        if (!info.applyMetadata(metadata)) qFatal("Missing playback metadata");
        info.applyControlReport(ControlCommand::createCommand(id, 2, 1));
        info.applyControlReport(ControlCommand::createCommand(id, 3));
        const auto change = ControlCommand::createCommand(id, 2);
        if (info.playbackCommand(id, 2) != change || info.playbackSettings().value(key, -1) != low ||
            !info.playbackCommand(id, low - 1).isEmpty() || !info.playbackCommand(id, 258).isEmpty() ||
            !info.playbackCommand(id + 256, 1).isEmpty())
            qFatal("Malformed or unconfirmed choice replaced a live playback value");
        info.applyControlReport(change);
        if (info.playbackSettings().value(key) != 2) qFatal("Missing playback confirmation");
    }
    info.applyMetadata(QByteArray(metadata).replace("9B47", "7B47"));
    if (!info.playbackCommand(0x35, 1).isEmpty()) qFatal("Old firmware got sleep detection");
    info.applyMetadata(QByteArray(metadata).replace("9B47", "9B47junk"));
    if (!info.playbackCommand(0x35, 1).isEmpty()) qFatal("Unknown firmware got sleep detection");
    info.reset();
    info.setModel(AirPodsModel::AirPodsPro3);
    if (!info.playbackCommand(0x26, 1).isEmpty()) qFatal("Missing report permitted a request");
    info.applyControlReport(ControlCommand::createCommand(0x39, 1));
    if (!info.playbackCommand(0x39, 1).isEmpty()) qFatal("Unrelated control reached playback settings");
    for (int id : {0x17, 0x18, 0x23, 0x25, 0x26, 0x34}) info.applyControlReport(ControlCommand::createCommand(id, 1));
    info.setModel(parseModelNumber("A3531"));
    if (info.playbackSettings().size() != 3 || !info.playbackCommand(0x25, 1).isEmpty())
        qFatal("USB-C case AirPods 5 got volume swipes");
    info.setModel(parseModelNumber("A3439"));
    if (info.playbackSettings().size() != 5 || info.playbackCommand(0x25, 1).isEmpty())
        qFatal("Wireless case AirPods 5 missing volume swipes");
    info.setModel(AirPodsModel::AirPodsMax2);
    if (info.playbackSettings().size() != 1 || info.playbackCommand(0x26, 1).isEmpty())
        qFatal("Headset exposed stem settings");
}

static void checkListeningReports()
{
    DeviceInfo info;
    if (!info.listeningModes().isEmpty() || info.noiseControlMode() != NoiseControlMode::Unknown)
        qFatal("Unknown devices must not start with listening options or a selected mode");
    const auto metadata = AirPodsPackets::Parse::METADATA + QByteArray(5, 0) +
        QByteArrayLiteral("Pods\0A3064\0Apple\0");
    if (!info.applyMetadata(metadata) || info.model() != AirPodsModel::AirPodsPro3 ||
        info.podIcon() != "podpro.png" || !info.oneBudANCSupported() || info.listeningModes() != QList<int>{1, 2, 3})
        qFatal("Unexpected Pro 3 listening options");
    if (info.applyMetadata(metadata.chopped(1)) || info.model() != AirPodsModel::AirPodsPro3)
        qFatal("Incomplete metadata replaced the live device");
    info.applyControlReport(AirPodsPackets::NoiseControl::OFF);
    if (!info.listeningModes().contains(0)) qFatal("An active Off mode needs no separate preference");
    info.applyControlReport(AirPodsPackets::AllowOffOption::DISABLED);
    if (info.listeningModes().contains(0)) qFatal("An explicit Off restriction must override the previous mode");
    info.applyControlReport(AirPodsPackets::NoiseControl::TRANSPARENCY);
    info.applyControlReport(AirPodsPackets::AllowOffOption::ENABLED);
    if (info.listeningModes() != QList<int>{0, 1, 2, 3}) qFatal("Allow Off not respected");
    info.applyControlReport(AirPodsPackets::AllowOffOption::DISABLED);
    info.applyControlReport(AirPodsPackets::NoiseControl::ADAPTIVE);
    info.applyControlReport(AirPodsPackets::AdaptiveNoise::getPacket(0));
    if (!info.adaptiveModeActive() || info.adaptiveNoiseLevel() || info.listeningModes().contains(0))
        qFatal("Adaptive state, zero strength or Off restriction lost");
    info.applyControlReport(AirPodsPackets::AdaptiveNoise::getPacket(100));
    info.applyControlReport(AirPodsPackets::AdaptiveNoise::getPacket(101));
    info.applyControlReport(ControlCommand::createCommand(0x2e, 22, 1));
    info.applyControlReport(AirPodsPackets::AdaptiveNoise::getPacket(42).chopped(1));
    info.applyControlReport(AirPodsPackets::NoiseControl::NOISE_CANCELLATION);
    info.applyControlReport(ControlCommand::createCommand(0x0d, 3, 1));
    if (info.adaptiveNoiseLevel() != 100 || info.noiseControlMode() != NoiseControlMode::NoiseCancellation)
        qFatal("Malformed control replaced a valid strength or stem report");
    info.applyControlReport(AirPodsPackets::ConversationalAwareness::ENABLED);
    info.applyControlReport(AirPodsPackets::ConversationalAwareness::DISABLED);
    if (info.acceptsSpeechEvents()) qFatal("Disabled conversation setting accepted a stale speech start");
    info.applyControlReport(AirPodsPackets::ConversationalAwareness::ENABLED);
    info.applyControlReport(AirPodsPackets::OneBudANCMode::ENABLED);
    info.applyControlReport(ControlCommand::createCommand(0x2c, 1, 1));
    if (!info.conversationalAwareness() || !info.oneBudANCMode() || !info.hearingAidEnabled())
        qFatal("Lost a valid switch or hearing report");
    info.reset();
    info.setModel(parseModelNumber("A2084"));
    if (info.listeningModes() != QList<int>{0, 1, 2} || !info.oneBudANCSupported() || info.hearingAidReported() ||
        !info.acceptsSpeechEvents())
        qFatal("A previous pair changed Pro 1 modes or hearing state");
    info.setModel(parseModelNumber("A3053"));
    if (!info.listeningModes().isEmpty() || info.oneBudANCSupported()) qFatal("Basic AirPods 4 got ANC");
    info.setModel(parseModelNumber("A3454"));
    if (!info.adaptiveSupported() || info.oneBudANCSupported() || info.podIcon() != "podmax.png")
        qFatal("AirPods Max 2 treated as earbuds");
}

static void checkWearAndProximity()
{
    EarDetection wear;
    const auto header = AirPodsPackets::Parse::EAR_DETECTION;
    const auto worn = header + QByteArray(2, 0);
    if (!wear.parseData(worn) || wear.parseData(worn) || wear.parseData(worn.chopped(1)) ||
        wear.parseData(QByteArray(8, 1)) || wear.parseData(header + QByteArray::fromHex("01ff")) ||
        wear.parseData(header + QByteArray::fromHex("0404")) || !wear.isPrimaryInEar() || !wear.isSecondaryInEar())
        qFatal("Duplicate, transitional or malformed wear report triggered playback");
    if (!wear.parseData(header + QByteArray::fromHex("0402")) || !wear.isPrimaryInEar() || !wear.allUncasedPodsInEar())
        qFatal("Transition of one bud masked a valid change on the other");
    if (!wear.parseData(header + QByteArray::fromHex("0102")) || wear.allUncasedPodsInEar() ||
        !wear.parseData(header + QByteArray::fromHex("0200")) || !wear.allUncasedPodsInEar() ||
        !wear.parseData(header + QByteArray::fromHex("0100")) || wear.allUncasedPodsInEar())
        qFatal("A single worn bud is ready only when its partner is in the case");
    const auto record = QByteArray::fromHex("0719012720220000000000") + QByteArray(16, 1);
    const auto other = QByteArray::fromHex("100105");
    const auto report = BleInfo::parse(other + record + other, {});
    if (!report || report->modelName != AirPodsModel::AirPodsPro3 || !report->primaryLeft ||
        !report->isPrimaryInEar || report->isSecondaryInEar || report->encryptedPayload != QByteArray(16, 1))
        qFatal("Lost paired proximity data beside other manufacturer records");
    auto docked = record;
    docked[5] = 0x0e;
    const auto both = BleInfo::parse(docked, {});
    if (!both || !both->reportsCase || both->isPrimaryInEar || both->isSecondaryInEar)
        qFatal("Docked buds were shown as worn");
    docked[5] = 0x5a;
    const auto single = BleInfo::parse(docked, {});
    if (!single || !single->reportsCase || single->isPrimaryInEar || !single->isSecondaryInEar)
        qFatal("Primary in the case masked the worn partner");
    for (int i = 0; i < record.size(); ++i)
        if (BleInfo::parse(record.left(i), {})) qFatal("Truncated proximity data accepted");
    if (BleInfo::parse(record + record, {}) || BleInfo::parse(record + char(7), {}) ||
        BleInfo::parse(QByteArray(record).replace(2, 1, QByteArray(1, 0)), {}))
        qFatal("Duplicate, malformed or pairing-mode proximity data accepted");
    for (char id : {0x30, 0x36}) {
        auto pods = record;
        pods[3] = id;
        const auto fifth = BleInfo::parse(pods, {});
        const auto expected = id == 0x30 ? AirPodsModel::AirPods5Wireless : AirPodsModel::AirPods5;
        if (!fifth || fifth->modelName != expected) qFatal("Missing AirPods 5 variant");
    }
}

int main()
{
    checkSettingsService();
    checkPlaybackSettings();
    checkListeningReports();
    checkWearAndProximity();
    DeviceInfo info;
    QTemporaryDir tmp;
    if (!tmp.isValid()) qFatal("Missing test settings directory");
    QSettings settings(tmp.filePath("devices.ini"), QSettings::IniFormat);
    info.setBluetoothAddress("00:11:22:33:44:55");
    info.setDeviceName("My AirPods");
    info.saveToSettings(settings);
    const auto prop = info.metaObject()->property(info.metaObject()->indexOfProperty("hearingAidEnabled"));
    if (!prop.isValid() || prop.isWritable() || info.hearingAidReported()) qFatal("Hearing Aid must be read-only and initially unknown");
    if (AirPodsPackets::HearingAid::parseState(AirPodsPackets::HearingAid::HEADER + char(1)).has_value() ||
        AirPodsPackets::HearingAid::parseState(ControlCommand::createCommand(0x2d, 1, 1)).has_value())
        qFatal("Truncated or unrelated packets cannot confirm a hearing setting");
    info.setHearingAidReport(AirPodsPackets::HearingAid::parseState(ControlCommand::createCommand(0x2c, 1, 2)));
    if (!info.hearingAidReported() || info.hearingAidEnabled()) qFatal("Lost enrolled Off");
    info.setHearingAidReport(AirPodsPackets::HearingAid::parseState(ControlCommand::createCommand(0x2c, 2, 1)));
    if (info.hearingAidReported()) qFatal("Contradictory status must remain unknown");
    info.setHearingAidReport(AirPodsPackets::HearingAid::parseState(ControlCommand::createCommand(0x2c, 1, 1)));
    if (!info.hearingAidEnabled()) qFatal("Missing Hearing Aid status");
    namespace OneBud = AirPodsPackets::OneBudANCMode;
    if (OneBud::ENABLED != ControlCommand::createCommand(0x1b, 1) ||
        OneBud::DISABLED != ControlCommand::createCommand(0x1b, 2) ||
        OneBud::parseState(OneBud::ENABLED) != true || OneBud::parseState(OneBud::DISABLED) != false ||
        OneBud::parseState(OneBud::HEADER) || OneBud::parseState(AirPodsPackets::ConversationalAwareness::ENABLED))
        qFatal("One Bud ANC must match its own complete control report");
    if (info.metaObject()->property(info.metaObject()->indexOfProperty("oneBudANCMode")).isWritable())
        qFatal("The switch must use the command sender");
    info.setOneBudANCMode(true);
    info.setConversationalAwareness(true);
    info.setAdaptiveNoiseLevel(70);
    info.reset();
    if (info.oneBudANCMode() || info.conversationalAwareness() || info.adaptiveNoiseLevel() != 50)
        qFatal("Listening settings leaked across connections");
    if (info.hearingAidReported() || !info.bluetoothAddress().isEmpty())
        qFatal("Disconnect must clear the live route and hearing status");
    DeviceInfo reopened;
    reopened.loadFromSettings(settings);
    if (reopened.deviceName() != "My AirPods" || !reopened.bluetoothAddress().isEmpty() || reopened.hearingAidReported())
        qFatal("Saved name must not restore a live route or hearing status");
    namespace Pairing = AirPodsPackets::MagicPairing;
    auto packet = Pairing::MAGIC_CLOUD_KEYS_HEADER + QByteArray::fromHex("01001000") + QByteArray(16, 0)
        + QByteArray::fromHex("04001000") + QByteArray(16, 0);
    if (!Pairing::parseMagicCloudKeysPacket(packet) || Pairing::parseMagicCloudKeysPacket(packet.chopped(1)))
        qFatal("Partial pairing responses must not replace saved settings");
    packet[27] = 0;
    if (Pairing::parseMagicCloudKeysPacket(packet)) qFatal("Invalid second record accepted as a pair");
    Battery *battery = info.getBattery();
    info.getEarDetection()->overrideEarDetectionStatus(true, false);
    int changed = 0;
    QObject::connect(&info, &DeviceInfo::primaryChanged, [&] { ++changed; });

    const auto left = QByteArray::fromHex("04014b0201");
    const auto right = QByteArray::fromHex("0201440201");
    const auto pair = AirPodsPackets::Parse::BATTERY_STATUS + char(2);
    if (!battery->parsePacket(pair + left + right) || !info.isLeftPodInEar() || info.isRightPodInEar())
        qFatal("Left primary should be in ear");
    if (!battery->parsePacket(pair + right + left) || info.isLeftPodInEar() || !info.isRightPodInEar() || changed != 2)
        qFatal("Primary changes must update the in-ear indicators");
    if (info.batteryStatus() != "Left: 75%, Right: 68%") qFatal("Missing case advertised as empty");
    if (battery->parsePacket(pair + left + left) || battery->parsePacket(pair + left) ||
        battery->parsePacket(pair + left + QByteArray::fromHex("0201650201")) || changed != 2)
        qFatal("Invalid battery records should be ignored atomically");
    if (!battery->parsePacket(pair + left + QByteArray::fromHex("0201ff0401")) || battery->isRightPodAvailable())
        qFatal("Unavailable pod still shown");

    const int beforeReset = changed;
    info.reset();
    if (changed != beforeReset + 1 || info.isLeftPodInEar() || info.isRightPodInEar())
        qFatal("Reset should clear both ear indicators and notify their bindings");
    info.getEarDetection()->overrideEarDetectionStatus(false, true);
    if (info.isLeftPodInEar() || info.isRightPodInEar()) qFatal("Previous role survived reset");
    QByteArray advert(16, char(0xff));
    advert[1] = 0;
    battery->parseEncryptedPacket(advert, true, true, false);
    if (!battery->isLeftPodAvailable() || battery->getLeftPodLevel() != 0 ||
        battery->isRightPodAvailable() || battery->isCaseAvailable())
        qFatal("A real zero is different from an unavailable advertising slot");
    advert[2] = 55;
    advert[3] = 25;
    battery->parseEncryptedPacket(advert, true, true, false);
    if (!battery->isRightPodAvailable() || !battery->isCaseAvailable()) qFatal("Missing available components");
    if (battery->trayLevel() != 0) qFatal("The tray should show an empty bud even with another charged bud");
    advert[1] = char(0xff);
    advert[3] = char(0xff);
    battery->parseEncryptedPacket(advert, true, false, false);
    if (info.batteryStatus() != "Right: 55%, Case: 25%") qFatal("Stale tray description after BLE update");
    if (battery->trayLevel() != 55) qFatal("The case must not count as a second bud");
    if (battery->isLeftPodAvailable() || !battery->isCaseAvailable() || battery->getCaseLevel() != 25)
        qFatal("Explicitly unavailable pod and omitted case should be handled separately");
    battery->parseEncryptedPacket(advert, true, true, false);
    if (battery->isCaseAvailable()) qFatal("Old case level survived an unavailable case reading");
    info.reset();
    advert[1] = 45;
    advert[2] = char(0x80 | 70);
    battery->parseEncryptedPacket(advert, false, false, true);
    if (!battery->isHeadsetAvailable() || !battery->isHeadsetCharging() || battery->getHeadsetLevel() != 70)
        qFatal("Headset should prefer the first mapped level and its charging bit");
    advert[1] = advert[2] = char(0xff);
    advert[3] = 33;
    battery->parseEncryptedPacket(advert, false, false, true);
    if (battery->trayLevel() != 33 || battery->isHeadsetCharging())
        qFatal("Headset should use the third slot when both preferred slots are unavailable");
    advert[3] = char(0x7f);
    battery->parseEncryptedPacket(advert, false, false, true);
    if (battery->isHeadsetAvailable() || battery->trayLevel()) qFatal("Stale headset level survived three missing slots");
    return 0;
}
