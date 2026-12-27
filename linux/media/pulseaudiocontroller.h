#ifndef PULSEAUDIOCONTROLLER_H
#define PULSEAUDIOCONTROLLER_H

#include <QString>
#include <QDeadlineTimer>
#include <QObject>
#include <pulse/pulseaudio.h>

struct PlaybackProfile {
    enum State { Missing, InUse, Stereo, Off } state = Missing;
    QString stereoName;

    static PlaybackProfile fromCard(const pa_card_info &card, const QString &previous);
};

class PulseAudioController : public QObject
{
    Q_OBJECT

public:
    explicit PulseAudioController(QObject *parent = nullptr);
    ~PulseAudioController();

    bool initialize();
    QString getDefaultSink();
    void lowerForConversation(const QString &deviceAddress, int stage, QDeadlineTimer fresh);
    void restoreAfterConversation();
    bool setCardProfile(const QString &cardName, const QString &profileName);
    QString getCardNameForDevice(const QString &macAddress);
    PlaybackProfile playbackProfile(const QString &cardName, const QString &previous = {});

private:
    QDeadlineTimer pendingSpeech;
    uint32_t pendingIndex = PA_INVALID_INDEX;
    QString conversationSink;
    uint32_t conversationIndex = PA_INVALID_INDEX;
    pa_cvolume originalVolume{};
    pa_cvolume loweredVolume{};
    uint32_t getUnmutedSinkVolume(const QString &name, pa_cvolume &volume);
    bool ownsConversationVolume();
    bool setSinkVolume(uint32_t index, const pa_cvolume &volume);

    pa_threaded_mainloop *m_mainloop;
    pa_context *m_context;
    bool m_initialized;

    static void contextStateCallback(pa_context *c, void *userdata);

    bool waitForOperation(pa_operation *op);
};

#endif // PULSEAUDIOCONTROLLER_H
