#pragma once

#include "enums.h"
#include <QByteArray>
#include <QMap>
#include <optional>

struct BleInfo
{
    using Model = AirpodsTrayApp::Enums::AirPodsModel;
    QString address;
    Model modelName;
    QByteArray encryptedPayload;
    bool primaryLeft;
    bool reportsCase;
    bool isPrimaryInEar;
    bool isSecondaryInEar;

    static std::optional<BleInfo> parse(const QByteArray &data, const QString &address)
    {
        static const QMap<quint16, Model> models = {
            {0x0220, Model::AirPods1}, {0x0F20, Model::AirPods2}, {0x1320, Model::AirPods3},
            {0x1920, Model::AirPods4}, {0x1B20, Model::AirPods4ANC},
            {0x0A20, Model::AirPodsMaxLightning}, {0x1F20, Model::AirPodsMaxUSBC},
            {0x0E20, Model::AirPodsPro}, {0x1420, Model::AirPodsPro2Lightning},
            {0x2420, Model::AirPodsPro2USBC}, {0x2720, Model::AirPodsPro3},
            {0x3020, Model::AirPods5Wireless}, {0x3620, Model::AirPods5}
        };
        // Other manufacturer records can precede or follow the paired proximity record.
        if (data.size() > 254) return std::nullopt;
        std::optional<BleInfo> result;
        for (int offset = 0; offset < data.size();) {
            if (data.size() - offset < 2) return std::nullopt;
            const auto *record = reinterpret_cast<const quint8 *>(data.constData() + offset);
            const int size = 2 + record[1];
            if (size > data.size() - offset) return std::nullopt;
            if (record[0] == 7) {
                if (result || size != 27 || record[2] != 1) return std::nullopt;
                const auto model = models.value((record[3] << 8) | record[4], Model::Unknown);
                if (model == Model::Unknown) return std::nullopt;
                const auto flags = record[5];
                const bool bothDocked = flags & 0x04;
                const bool primaryDocked = flags & 0x40;
                const bool otherDocked = primaryDocked != bool(flags & 0x10);
                result = BleInfo{address, model, data.mid(offset + 11, 16), bool(flags & 0x20),
                                 primaryDocked || bothDocked,
                                 !bothDocked && !primaryDocked && (flags & 0x02),
                                 !bothDocked && !otherDocked && (flags & (primaryDocked ? 0x02 : 0x08))};
            }
            offset += size;
        }
        return result;
    }
};
