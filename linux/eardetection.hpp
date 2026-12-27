#pragma once

#include <QObject>
#include <QByteArray>
#include "airpods_packets.h"
#include "logger.h"

class EarDetection : public QObject
{
    Q_OBJECT

public:
    enum class EarDetectionStatus
    {
        InEar,
        NotInEar,
        InCase,
        Disconnected,
    };
    Q_ENUM(EarDetectionStatus)

    explicit EarDetection(QObject *parent = nullptr) : QObject(parent)
    {
        reset();
    }

    void reset()
    {
        primaryStatus = EarDetectionStatus::Disconnected;
        secondaryStatus = EarDetectionStatus::Disconnected;
        emit statusChanged();
    }

    bool parseData(const QByteArray &data)
    {
        if (data.size() != 8 || !data.startsWith(AirPodsPackets::Parse::EAR_DETECTION))
            return false;

        const auto first = static_cast<quint8>(data[6]);
        const auto second = static_cast<quint8>(data[7]);
        if (first > 4 || second > 4) return false;

        // 04 means in motion. Keep each bud's last stable state.
        const auto primary = first == 4 ? primaryStatus : static_cast<EarDetectionStatus>(first);
        const auto secondary = second == 4 ? secondaryStatus : static_cast<EarDetectionStatus>(second);
        if (primary == primaryStatus && secondary == secondaryStatus) return false;
        primaryStatus = primary;
        secondaryStatus = secondary;
        LOG_DEBUG("Parsed Ear Detection Status: Primary - " << primaryStatus
                  << ", Secondary - " << secondaryStatus);
        emit statusChanged();

        return true;
    }
    void overrideEarDetectionStatus(bool primaryInEar, bool secondaryInEar)
    {
        primaryStatus = primaryInEar ? EarDetectionStatus::InEar : EarDetectionStatus::NotInEar;
        secondaryStatus = secondaryInEar ? EarDetectionStatus::InEar : EarDetectionStatus::NotInEar;
        emit statusChanged();
    }

    bool isPrimaryInEar() const { return primaryStatus == EarDetectionStatus::InEar; }
    bool isSecondaryInEar() const { return secondaryStatus == EarDetectionStatus::InEar; }
    bool oneOrMorePodsInCase() const { return primaryStatus == EarDetectionStatus::InCase || secondaryStatus == EarDetectionStatus::InCase; }
    bool oneOrMorePodsInEar() const { return isPrimaryInEar() || isSecondaryInEar(); }
    bool allUncasedPodsInEar() const
    {
        return (isPrimaryInEar() && isSecondaryInEar()) || (oneOrMorePodsInEar() && oneOrMorePodsInCase());
    }

    EarDetectionStatus getprimaryStatus() const { return primaryStatus; }
    EarDetectionStatus getsecondaryStatus() const { return secondaryStatus; }

signals:
    void statusChanged();

private:
    EarDetectionStatus primaryStatus = EarDetectionStatus::Disconnected;
    EarDetectionStatus secondaryStatus = EarDetectionStatus::Disconnected;
};
