#include "media/mediacontroller.h"
#include "logger.h"
#include <QCoreApplication>
#include <QDBusConnection>
#include <QProcess>
#include <QThread>
#include <QTimer>

Q_LOGGING_CATEGORY(librepods, "librepods")

class TestPlayer : public QObject {
    Q_OBJECT
    Q_CLASSINFO("D-Bus Interface", "org.mpris.MediaPlayer2.Player")
    Q_PROPERTY(QString PlaybackStatus MEMBER status)
public:
    QString status = "Playing";
    int plays = 0;
public slots:
    void Pause() { status = "Paused"; }
    void Play() { status = "Playing"; ++plays; }
};

static QByteArray pactl(const QStringList &args)
{
    QProcess command;
    command.start("pactl", args);
    if (!command.waitForFinished(2000) || command.exitCode() != 0)
        qFatal("pactl failed: %s", command.readAllStandardError().constData());
    return command.readAllStandardOutput();
}

static void checkProfiles()
{
    pa_card_profile_info2 aac{"a2dp-sink-aac", nullptr, 1, 0, 10, 1};
    pa_card_profile_info2 sbc{"a2dp-sink-sbc", nullptr, 1, 0, 20, 1};
    pa_card_profile_info2 mic{"headset-head-unit", nullptr, 1, 1, 30, 1};
    pa_card_profile_info2 off{"off", nullptr, 0, 0, 0, 1};
    pa_card_profile_info2 *profiles[]{&aac, &sbc, &mic, &off, nullptr};
    pa_card_info card{};
    card.n_profiles = 4;
    card.profiles2 = profiles;
    const auto select = [&](const QString &previous = {}) { return PlaybackProfile::fromCard(card, previous); };
    if (select().state != PlaybackProfile::Missing) qFatal("Unknown active profile must not be changed");
    card.active_profile2 = &mic;
    if (select().state != PlaybackProfile::InUse || !select().stereoName.isEmpty())
        qFatal("Active call profile exposed for a stereo change");
    card.active_profile2 = &aac;
    if (select().state != PlaybackProfile::Stereo || select(sbc.name).stereoName != aac.name)
        qFatal("Current codec lost to a cached selection");
    card.active_profile2 = &off;
    if (select().state != PlaybackProfile::Off || select().stereoName != sbc.name ||
        select(aac.name).stereoName != aac.name) qFatal("Desktop priority or previous codec ignored");
    aac.available = 0;
    if (select(aac.name).stereoName != sbc.name) qFatal("Restoring an unavailable codec");
    sbc.available = 0;
    if (!select().stereoName.isEmpty()) qFatal("Unavailable profile replaced a missing stereo profile");
    pa_card_profile_info legacy{"a2dp_sink", nullptr, 1, 0, 10};
    card.profiles2 = nullptr;
    card.profiles = &legacy;
    card.n_profiles = 1;
    if (select().stereoName != legacy.name) qFatal("Lost PulseAudio stereo profile");
}

int main(int argc, char **argv)
{
    QCoreApplication app(argc, argv);
    if (app.arguments().contains("--profiles")) {
        checkProfiles();
        return 0;
    }
    const QString mac = "AA_BB_CC_DD_EE_FF";
    const QString buds = "bluez_output." + mac + ".1";
    const auto volume = [](const QString &sink) { return pactl({"get-sink-volume", sink}); };
    if (qgetenv("PULSE_SERVER") != "unix:" + qgetenv("PULSE_RUNTIME_PATH") + "/native" ||
        !pactl({"list", "short", "modules"}).contains("sink_name=other channels=2"))
        qFatal("Run using with-test-audio.sh");

    const auto addBuds = [&] {
        return QString::fromUtf8(pactl({"load-module", "module-null-sink", "sink_name=" + buds, "channels=2"}).trimmed());
    };
    const auto originalId = addBuds();
    pactl({"set-default-sink", buds});
    pactl({"set-sink-volume", buds, "41239", "32820"});
    const auto initial = volume(buds);
    const auto other = volume("other");
    MediaController media;
    media.setConnectedDeviceMacAddress(mac);
    TestPlayer player;
    auto bus = QDBusConnection::sessionBus();
    if (!bus.registerService("org.mpris.MediaPlayer2.LibrePodsTest") ||
        !bus.registerObject("/org/mpris/MediaPlayer2", &player,
                            QDBusConnection::ExportAllProperties | QDBusConnection::ExportAllSlots))
        qFatal("Missing test media player");
    media.pause();
    if (player.status != "Paused") qFatal("Failed to pause the playing session");
    media.setConnectedDeviceMacAddress({});
    media.setConnectedDeviceMacAddress(mac);
    media.play();
    if (player.plays) qFatal("Disconnect retained a pause from the old pair");
    player.status = "Playing";
    media.pause();
    media.setEarDetectionBehavior(MediaController::Disabled);
    media.setEarDetectionBehavior(MediaController::PauseWhenOneRemoved);
    media.play();
    if (player.plays) qFatal("Disabling ear detection retained an old pause");
    player.status = "Playing";
    media.pause();
    player.status = "Stopped";
    media.play();
    if (player.plays) qFatal("A stopped player was restarted");
    player.status = "Playing";
    media.pause();
    media.pause();
    media.play();
    media.play();
    if (player.plays != 1) qFatal("Duplicate ear reports lost or repeated a successful pause");
    media.pause();
    if (!bus.unregisterService("org.mpris.MediaPlayer2.LibrePodsTest")) qFatal("Test player did not exit");
    media.play();
    if (player.plays != 1) qFatal("A retired player was restarted");
    auto *audio = media.findChild<PulseAudioController *>();
    if (!audio || audio->setCardProfile("absent", "a2dp-sink"))
        qFatal("A rejected profile switch must report failure");
    if (audio->playbackProfile("absent").state != PlaybackProfile::Missing)
        qFatal("An absent card has no usable profiles");

    // Null sinks do not publish Bluetooth cards. Retry once without disturbing them.
    media.activateA2dpProfile();
    auto *retry = media.findChild<QTimer *>(QString(), Qt::FindDirectChildrenOnly);
    if (!retry || !retry->isActive() || !retry->isSingleShot()) qFatal("Missing profile retry");
    media.removeAudioOutputDevice();
    if (retry->isActive()) qFatal("Pending activation survived output removal");
    media.activateA2dpProfile();
    media.setConnectedDeviceMacAddress({});
    if (retry->isActive() || volume("other") != other || volume(buds) != initial)
        qFatal("Profile recovery survived disconnect or touched a different output");
    media.setConnectedDeviceMacAddress(mac);

    const auto event = [&](char flag) {
        media.handleConversationalAwareness(QByteArray::fromHex("040004004b00020001") + flag);
    };
    const auto mute = [&](bool muted) { pactl({"set-sink-mute", buds, muted ? "1" : "0"}); };
    mute(true);
    event(1);
    if (volume(buds) != initial) qFatal("Speech rewrote a muted output");
    event(8);
    mute(false);
    event(1);
    const auto lowered = volume(buds);
    if (!lowered.contains("8247 /") || !lowered.contains("6564 /")) qFatal("Wrong channel volumes");
    event(1);
    if (volume(buds) != lowered) qFatal("Repeated speech stacked");
    event(8);
    if (volume(buds) != initial) qFatal("Disable did not restore balance");

    media.handleConversationalAwareness(QByteArray::fromHex("040004004b0002000101"), QDeadlineTimer(0));
    event(2);
    event(12);
    if (volume(buds) != initial) qFatal("Stale, isolated or provisional speech lowered the output");
    event(2);
    if (volume(buds) != lowered) qFatal("Confirmed alternate speech start ignored");
    event(10);
    event(12);
    event(6);
    event(2);
    if (volume(buds) != initial) qFatal("Cancelled conversation left an active or pending reduction");

    event(1);
    mute(true);
    media.setConnectedDeviceMacAddress({});
    if (volume(buds) != lowered || !pactl({"get-sink-mute", buds}).contains("yes"))
        qFatal("Handoff overrode a manual mute");
    media.setConnectedDeviceMacAddress(mac);
    mute(false);
    pactl({"set-sink-volume", buds, "41239", "32820"});

    for (char end : {4, 6, 7, 8, 9, 10}) {
        event(1);
        for (char active : {2, 3, 5, 0xff}) {
            event(active);
            if (volume(buds) != lowered) qFatal("Speech or unknown stage restored too early");
        }
        media.handleConversationalAwareness(QByteArray(9, 0) + end);
        if (volume(buds) != lowered) qFatal("Malformed report ended speech");
        event(end);
        if (volume(buds) != initial) qFatal("Terminal stage left the output quiet");
    }

    event(1);
    pactl({"set-default-sink", "other"});
    for (int i = 0; i < 50 && volume(buds) != initial; ++i) {
        QCoreApplication::processEvents();
        QThread::msleep(10);
    }
    if (volume(buds) != initial) qFatal("Route change left the AirPods quiet");
    event(1);
    event(2);
    if (volume("other") != other) qFatal("Changed another output");
    pactl({"set-default-sink", buds});
    event(1);
    pactl({"set-sink-volume", buds, "33001"});
    const auto manual = volume(buds);
    event(1);
    event(2);
    event(9);
    if (volume(buds) != manual) qFatal("Overrode manual change");
    event(1);
    media.setConnectedDeviceMacAddress({});
    event(1);
    if (volume(buds) != manual) qFatal("Stale device after disconnect");

    media.setConnectedDeviceMacAddress(mac);
    event(1);
    pactl({"unload-module", originalId});
    const auto replacementId = addBuds();
    // Same name and level, different output. It does not own the original restore.
    pactl({"set-sink-volume", buds, "6600"});
    const auto replacement = volume(buds);
    event(9);
    if (volume(buds) != replacement) qFatal("Restored onto a replacement sink");
    pactl({"set-default-sink", buds});
    event(1);
    pactl({"unload-module", replacementId});
    event(8); // A negative lookup result must wake the PulseAudio waiter.
    if (volume("other") != other) qFatal("Missing AirPods affected another output");
}

#include "conversation-volume.moc"
