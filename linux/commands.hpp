#pragma once

#include "airpods_packets.h"
#include <QLocalServer>
#include <QLocalSocket>
#include <QTimer>
#include <functional>

namespace LocalCommands {
inline constexpr char accepted[] = "ok\n";
inline constexpr char invalid[] = "Invalid command\n";
inline constexpr char disconnected[] = "No AirPods connected\n";
inline constexpr char unavailable[] = "Listening mode unavailable for this device or configuration\n";
inline constexpr char writeFailed[] = "Could not queue the AirPods command\n";
inline constexpr int maxLineSize = 64;

using AirpodsTrayApp::Enums::NoiseControlMode;
inline NoiseControlMode noiseMode(const QByteArray &command)
{
    if (command == "noise:off") return NoiseControlMode::Off;
    if (command == "noise:anc") return NoiseControlMode::NoiseCancellation;
    if (command == "noise:transparency") return NoiseControlMode::Transparency;
    if (command == "noise:adaptive") return NoiseControlMode::Adaptive;
    return NoiseControlMode::Unknown;
}

inline bool queuePacket(QIODevice *device, const QByteArray &packet)
{
    return device && !packet.isEmpty() && device->write(packet) == packet.size();
}

// Each CLI connection carries one line. The single-instance launcher sends "reopen".
inline void serve(QLocalServer &server, QObject *owner, std::function<void()> reopen,
                  std::function<QIODevice *()> currentAirPods, std::function<QList<int>()> modes)
{
    QObject::connect(&server, &QLocalServer::newConnection, owner, [&server, owner, reopen, currentAirPods, modes] {
        while (auto *client = server.nextPendingConnection()) {
            QObject::connect(client, &QLocalSocket::disconnected, client, &QObject::deleteLater);
            client->setReadBufferSize(maxLineSize);
            QTimer::singleShot(1500, client, &QLocalSocket::abort);
            QObject::connect(client, &QLocalSocket::readyRead, owner, [client, reopen, currentAirPods, modes] {
                if (client->state() != QLocalSocket::ConnectedState) return;
                if (client->peek(maxLineSize) == "reopen") {
                    client->readAll();
                    reopen();
                } else {
                    if (!client->canReadLine() && client->bytesAvailable() < maxLineSize) return;
                    const auto request = client->readAll();
                    const auto mode = request.endsWith('\n') ? noiseMode(request.chopped(1)) : NoiseControlMode::Unknown;
                    if (mode == NoiseControlMode::Unknown) client->write(invalid);
                    else if (auto *device = currentAirPods()) {
                        if (!modes().contains(int(mode))) client->write(unavailable);
                        else client->write(queuePacket(device, AirPodsPackets::NoiseControl::getPacketForMode(mode)) ? accepted : writeFailed);
                    } else client->write(disconnected);
                }
                client->disconnectFromServer();
            });
        }
    });
}
}
