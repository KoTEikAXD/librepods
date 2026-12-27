#include "pulseaudiocontroller.h"
#include "logger.h"
namespace {
struct PulseWrite {
    pa_threaded_mainloop *loop;
    bool success = false;

    static void complete(pa_context *, int success, void *data) {
        auto &result = *static_cast<PulseWrite *>(data);
        result.success = success != 0;
        pa_threaded_mainloop_signal(result.loop, 0);
    }
};
}

PulseAudioController::PulseAudioController(QObject *parent)
    : QObject(parent), m_mainloop(nullptr), m_context(nullptr), m_initialized(false)
{
}

PulseAudioController::~PulseAudioController()
{
    restoreAfterConversation();
    if (m_mainloop)
        pa_threaded_mainloop_stop(m_mainloop);
    if (m_context)
    {
        pa_context_disconnect(m_context);
        pa_context_unref(m_context);
    }
    if (m_mainloop)
    {
        pa_threaded_mainloop_free(m_mainloop);
    }
}

bool PulseAudioController::initialize()
{
    m_mainloop = pa_threaded_mainloop_new();
    if (!m_mainloop)
    {
        LOG_ERROR("Failed to create PulseAudio mainloop");
        return false;
    }

    pa_mainloop_api *api = pa_threaded_mainloop_get_api(m_mainloop);
    m_context = pa_context_new(api, "LibrePods");
    if (!m_context)
    {
        LOG_ERROR("Failed to create PulseAudio context");
        return false;
    }

    pa_context_set_state_callback(m_context, contextStateCallback, this);
    
    if (pa_threaded_mainloop_start(m_mainloop) < 0)
    {
        LOG_ERROR("Failed to start PulseAudio mainloop");
        return false;
    }

    pa_threaded_mainloop_lock(m_mainloop);
    
    if (pa_context_connect(m_context, nullptr, PA_CONTEXT_NOFLAGS, nullptr) < 0)
    {
        LOG_ERROR("Failed to connect to PulseAudio");
        pa_threaded_mainloop_unlock(m_mainloop);
        return false;
    }

    // Wait for context to be ready
    while (pa_context_get_state(m_context) != PA_CONTEXT_READY)
    {
        if (!PA_CONTEXT_IS_GOOD(pa_context_get_state(m_context)))
        {
            LOG_ERROR("PulseAudio context failed");
            pa_threaded_mainloop_unlock(m_mainloop);
            return false;
        }
        pa_threaded_mainloop_wait(m_mainloop);
    }

    // Pulse callbacks hold the mainloop lock. Query the route on the Qt thread.
    pa_context_set_subscribe_callback(m_context, [](pa_context *, pa_subscription_event_type_t event, uint32_t index, void *data) {
        auto *audio = static_cast<PulseAudioController *>(data);
        QMetaObject::invokeMethod(audio, [audio, event, index] {
            const auto facility = event & PA_SUBSCRIPTION_EVENT_FACILITY_MASK;
            if (facility == PA_SUBSCRIPTION_EVENT_SERVER || index == audio->pendingIndex)
                audio->pendingIndex = PA_INVALID_INDEX;
            if (audio->conversationSink.isEmpty()) return;
            if (facility == PA_SUBSCRIPTION_EVENT_SERVER) {
                if (audio->conversationSink != audio->getDefaultSink()) audio->restoreAfterConversation();
            } else if (index == audio->conversationIndex && !audio->ownsConversationVolume()) {
                // Keep the speech session open so another start cannot undo a manual change.
                audio->conversationIndex = PA_INVALID_INDEX;
            }
        }, Qt::QueuedConnection);
    }, this);
    const auto events = pa_subscription_mask_t(PA_SUBSCRIPTION_MASK_SERVER | PA_SUBSCRIPTION_MASK_SINK);
    if (auto *op = pa_context_subscribe(m_context, events, nullptr, nullptr))
        pa_operation_unref(op);
    pa_threaded_mainloop_unlock(m_mainloop);
    m_initialized = true;
    LOG_INFO("PulseAudio controller initialized");
    return true;
}

void PulseAudioController::contextStateCallback(pa_context *c, void *userdata)
{
    PulseAudioController *controller = static_cast<PulseAudioController*>(userdata);
    pa_threaded_mainloop_signal(controller->m_mainloop, 0);
}

QString PulseAudioController::getDefaultSink()
{
    if (!m_initialized) return QString();

    struct CallbackData {
        QString sinkName;
        pa_threaded_mainloop *mainloop;
    } data;
    data.mainloop = m_mainloop;

    auto callback = [](pa_context *c, const pa_server_info *info, void *userdata) {
        CallbackData *d = static_cast<CallbackData*>(userdata);
        if (info && info->default_sink_name)
        {
            d->sinkName = QString::fromUtf8(info->default_sink_name);
        }
        pa_threaded_mainloop_signal(d->mainloop, 0);
    };

    pa_threaded_mainloop_lock(m_mainloop);
    pa_operation *op = pa_context_get_server_info(m_context, callback, &data);
    if (op)
    {
        waitForOperation(op);
        pa_operation_unref(op);
    }
    pa_threaded_mainloop_unlock(m_mainloop);

    return data.sinkName;
}

uint32_t PulseAudioController::getUnmutedSinkVolume(const QString &name, pa_cvolume &volume)
{
    struct Result {
        pa_threaded_mainloop *loop;
        pa_cvolume &volume;
        uint32_t index = PA_INVALID_INDEX;
    } result{m_mainloop, volume};

    auto read = [](pa_context *, const pa_sink_info *info, int eol, void *data) {
        auto &result = *static_cast<Result *>(data);
        if (info && !info->mute && pa_cvolume_valid(&info->volume)) {
            result.index = info->index;
            result.volume = info->volume;
        }
        // A removed device returns a negative end marker.
        if (eol != 0) pa_threaded_mainloop_signal(result.loop, 0);
    };
    pa_threaded_mainloop_lock(m_mainloop);
    auto *op = pa_context_get_sink_info_by_name(m_context, name.toUtf8().constData(), read, &result);
    const bool done = waitForOperation(op);
    if (op) pa_operation_unref(op);
    pa_threaded_mainloop_unlock(m_mainloop);
    return done ? result.index : PA_INVALID_INDEX;
}

bool PulseAudioController::setSinkVolume(uint32_t index, const pa_cvolume &volume)
{
    PulseWrite result{m_mainloop};
    pa_threaded_mainloop_lock(m_mainloop);
    auto *op = pa_context_set_sink_volume_by_index(m_context, index, &volume, PulseWrite::complete, &result);
    const bool done = waitForOperation(op);
    if (op) pa_operation_unref(op);
    pa_threaded_mainloop_unlock(m_mainloop);
    return done && result.success;
}

void PulseAudioController::lowerForConversation(const QString &deviceAddress, int stage, QDeadlineTimer fresh)
{
    // Pro 3 can start with 0C followed by 02. An isolated 02 cannot start a reduction.
    if (stage == 2 && (pendingIndex == PA_INVALID_INDEX || pendingSpeech.hasExpired())) return;
    if (stage == 12 && pendingIndex != PA_INVALID_INDEX && !pendingSpeech.hasExpired()) return;
    const auto pending = pendingIndex;
    pendingIndex = PA_INVALID_INDEX;
    const QString sink = getDefaultSink();
    if (!conversationSink.isEmpty()) {
        if (conversationSink != sink) restoreAfterConversation();
        return;
    }
    if (deviceAddress.isEmpty() || !sink.startsWith("bluez") ||
        !sink.contains(deviceAddress, Qt::CaseInsensitive)) return;

    const auto index = getUnmutedSinkVolume(sink, originalVolume);
    if (index == PA_INVALID_INDEX || pa_cvolume_is_muted(&originalVolume) || fresh.hasExpired()) return;
    if (stage == 12) {
        pendingIndex = index;
        pendingSpeech = fresh;
        return;
    }
    if (stage == 2 && (index != pending || pendingSpeech.hasExpired())) return;
    loweredVolume = originalVolume;
    for (int i = 0; i < loweredVolume.channels; ++i)
        loweredVolume.values[i] /= 5;
    if (setSinkVolume(index, loweredVolume)) {
        conversationSink = sink;
        conversationIndex = index;
    }
}

bool PulseAudioController::ownsConversationVolume()
{
    if (conversationIndex == PA_INVALID_INDEX) return false;
    pa_cvolume current{};
    return getUnmutedSinkVolume(conversationSink, current) == conversationIndex &&
           pa_cvolume_equal(&current, &loweredVolume);
}

void PulseAudioController::restoreAfterConversation()
{
    pendingIndex = PA_INVALID_INDEX;
    if (conversationSink.isEmpty()) return;
    const bool restore = ownsConversationVolume();
    conversationSink.clear();
    if (restore) setSinkVolume(conversationIndex, originalVolume);
}

bool PulseAudioController::setCardProfile(const QString &cardName, const QString &profileName)
{
    if (!m_initialized) return false;

    PulseWrite result{m_mainloop};
    pa_threaded_mainloop_lock(m_mainloop);
    auto *op = pa_context_set_card_profile_by_name(m_context, cardName.toUtf8().constData(),
        profileName.toUtf8().constData(), PulseWrite::complete, &result);
    const bool done = waitForOperation(op);
    if (op) pa_operation_unref(op);
    pa_threaded_mainloop_unlock(m_mainloop);
    return done && result.success;
}

QString PulseAudioController::getCardNameForDevice(const QString &macAddress)
{
    if (!m_initialized) return QString();

    struct CallbackData {
        QString cardName;
        QString targetMac;
        pa_threaded_mainloop *mainloop;
    } data;
    data.targetMac = macAddress;
    data.mainloop = m_mainloop;

    auto callback = [](pa_context *c, const pa_card_info *info, int eol, void *userdata) {
        CallbackData *d = static_cast<CallbackData*>(userdata);
        if (eol != 0)
        {
            pa_threaded_mainloop_signal(d->mainloop, 0);
            return;
        }
        if (info)
        {
            QString name = QString::fromUtf8(info->name);
            if (name.startsWith("bluez") && name.contains(d->targetMac, Qt::CaseInsensitive))
            {
                d->cardName = name;
                pa_threaded_mainloop_signal(d->mainloop, 0);
            }
        }
    };

    pa_threaded_mainloop_lock(m_mainloop);
    pa_operation *op = pa_context_get_card_info_list(m_context, callback, &data);
    if (op)
    {
        waitForOperation(op);
        pa_operation_unref(op);
    }
    pa_threaded_mainloop_unlock(m_mainloop);

    return data.cardName;
}

PlaybackProfile PlaybackProfile::fromCard(const pa_card_info &card, const QString &previous)
{
    const auto stereo = [](const QString &name) {
        return name == "a2dp_sink" || name == "a2dp-sink" || name.startsWith("a2dp-sink-");
    };
    const auto active = QString::fromUtf8(card.active_profile2 ? card.active_profile2->name :
                                          card.active_profile ? card.active_profile->name : nullptr);
    if (active.isEmpty()) return {};
    if (stereo(active)) return {Stereo, active};
    if (active != "off") return {InUse, {}};

    // Restore the user's codec if possible, otherwise follow the server's priority.
    QString best;
    uint32_t priority = 0;
    for (uint32_t i = 0; i < card.n_profiles; ++i) {
        const auto *profile = card.profiles2 ? card.profiles2[i] : nullptr;
        if (card.profiles2 ? !profile || !profile->available : !card.profiles) continue;
        const auto name = QString::fromUtf8(profile ? profile->name : card.profiles[i].name);
        if (!stereo(name)) continue;
        if (name == previous) return {Off, name};
        const auto rank = profile ? profile->priority : card.profiles[i].priority;
        if (best.isEmpty() || rank > priority) {
            best = name;
            priority = rank;
        }
    }
    return {Off, best};
}

PlaybackProfile PulseAudioController::playbackProfile(const QString &cardName, const QString &previous)
{
    if (!m_initialized || cardName.isEmpty()) return {};
    struct Result {
        pa_threaded_mainloop *loop;
        const QString &previous;
        PlaybackProfile profile;
    } result{m_mainloop, previous, {}};
    auto callback = [](pa_context *, const pa_card_info *info, int eol, void *userdata) {
        auto &result = *static_cast<Result *>(userdata);
        if (info) result.profile = PlaybackProfile::fromCard(*info, result.previous);
        if (eol) pa_threaded_mainloop_signal(result.loop, 0);
    };

    pa_threaded_mainloop_lock(m_mainloop);
    auto *op = pa_context_get_card_info_by_name(m_context, cardName.toUtf8().constData(), callback, &result);
    const bool done = waitForOperation(op);
    if (op) pa_operation_unref(op);
    pa_threaded_mainloop_unlock(m_mainloop);
    return done ? result.profile : PlaybackProfile{};
}

bool PulseAudioController::waitForOperation(pa_operation *op)
{
    if (!op) return false;

    while (pa_operation_get_state(op) == PA_OPERATION_RUNNING)
    {
        pa_threaded_mainloop_wait(m_mainloop);
    }

    return pa_operation_get_state(op) == PA_OPERATION_DONE;
}
