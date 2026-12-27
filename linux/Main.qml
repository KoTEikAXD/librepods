pragma ComponentBehavior: Bound

import QtQuick 2.15
import QtQuick.Controls 2.15
import QtQml 2.15
import me.kavishdevar.DeviceInfo 1.0

ApplicationWindow {
    id: mainWindow
    visible: !airPodsTrayApp.hideOnStart
    width: 480
    height: 400
    title: "LibrePods"
    objectName: "mainWindowObject"

    onClosing: mainWindow.visible = false

    function reopen(pageToLoad) {
        if (pageToLoad == "settings")
        {
            if (stackView.depth == 1)
            {
                stackView.push(settingsPage)
            }
        }
        else
        {
            if (stackView.depth > 1)
            {
                stackView.pop()
            }
        }

        if (!mainWindow.visible) {
            mainWindow.visible = true
        }
        raise()
        requestActivate()
    }

    // Mouse area for handling back/forward navigation
    MouseArea {
        anchors.fill: parent
        acceptedButtons: Qt.BackButton | Qt.ForwardButton
        onClicked: (mouse) => {
            if (mouse.button === Qt.BackButton && stackView.depth > 1) {
                stackView.pop()
            } else if (mouse.button === Qt.ForwardButton) {
                console.log("Forward button pressed")
            }
        }
    }

    StackView {
        id: stackView
        anchors.fill: parent
        initialItem: mainPage
    }

    FontLoader {
        id: iconFont
        source: "qrc:/icons/assets/fonts/SF-Symbols-6.ttf"
    }

    Component {
        id: mainPage
        ScrollView {
            id: mainScroll
            contentWidth: mainColumn.width
            contentHeight: mainColumn.implicitHeight
            Column {
                id: mainColumn
                width: Math.max(implicitWidth, mainScroll.availableWidth)
                spacing: 20
                padding: 20

                // Connection status indicator (Apple-like pill shape)
                Rectangle {
                    anchors.horizontalCenter: parent.horizontalCenter
                    anchors.topMargin: 10
                    width: 120
                    height: 24
                    radius: 12
                    color: airPodsTrayApp.airpodsConnected ? "#30D158" : "#FF453A"
                    opacity: 0.8
                    visible: !airPodsTrayApp.airpodsConnected

                    Label {
                        anchors.centerIn: parent
                        text: airPodsTrayApp.airpodsConnected ? qsTr("Connected") : qsTr("Disconnected")
                        color: "white"
                        font.pixelSize: 12
                        font.weight: Font.Medium
                    }
                }

                // Battery Indicator Row
                Row {
                    anchors.horizontalCenter: parent.horizontalCenter
                    spacing: 8

                    PodColumn {
                        visible: airPodsTrayApp.deviceInfo.battery.leftPodAvailable
                        inEar: airPodsTrayApp.deviceInfo.leftPodInEar
                        iconSource: "qrc:/icons/assets/" + airPodsTrayApp.deviceInfo.podIcon
                        batteryLevel: airPodsTrayApp.deviceInfo.battery.leftPodLevel
                        isCharging: airPodsTrayApp.deviceInfo.battery.leftPodCharging
                        indicator: "L"
                    }

                    PodColumn {
                        visible: airPodsTrayApp.deviceInfo.battery.rightPodAvailable
                        inEar: airPodsTrayApp.deviceInfo.rightPodInEar
                        iconSource: "qrc:/icons/assets/" + airPodsTrayApp.deviceInfo.podIcon
                        batteryLevel: airPodsTrayApp.deviceInfo.battery.rightPodLevel
                        isCharging: airPodsTrayApp.deviceInfo.battery.rightPodCharging
                        indicator: "R"
                    }

                    PodColumn {
                        visible: airPodsTrayApp.deviceInfo.battery.caseAvailable
                        inEar: true
                        iconSource: "qrc:/icons/assets/" + airPodsTrayApp.deviceInfo.caseIcon
                        batteryLevel: airPodsTrayApp.deviceInfo.battery.caseLevel
                        isCharging: airPodsTrayApp.deviceInfo.battery.caseCharging
                    }

                    PodColumn {
                        visible: airPodsTrayApp.deviceInfo.battery.headsetAvailable
                        inEar: true
                        iconSource: "qrc:/icons/assets/" + airPodsTrayApp.deviceInfo.podIcon
                        batteryLevel: airPodsTrayApp.deviceInfo.battery.headsetLevel
                        isCharging: airPodsTrayApp.deviceInfo.battery.headsetCharging
                    }
                }

                SegmentedControl {
                    readonly property var modes: airPodsTrayApp.deviceInfo.listeningModes
                    readonly property var labels: [qsTr("Off"), qsTr("Noise Cancellation"), qsTr("Transparency"), qsTr("Adaptive")]
                    anchors.horizontalCenter: parent.horizontalCenter
                    model: modes.map(mode => labels[mode])
                    currentIndex: modes.indexOf(airPodsTrayApp.deviceInfo.noiseControlMode)
                    onActivated: index => airPodsTrayApp.setNoiseControlModeInt(modes[index])
                    visible: airPodsTrayApp.airpodsConnected && modes.length > 0
                }

                Slider {
                    id: adaptiveSlider
                    property string dragAddress
                    visible: airPodsTrayApp.airpodsConnected && airPodsTrayApp.deviceInfo.adaptiveSupported
                             && airPodsTrayApp.deviceInfo.adaptiveModeActive
                    from: 0
                    to: 100
                    stepSize: 1
                    snapMode: Slider.SnapAlways
                    Accessible.name: levelLabel.text
                    Binding on value {
                        when: !adaptiveSlider.dragAddress
                        value: airPodsTrayApp.deviceInfo.adaptiveNoiseLevel
                        restoreMode: Binding.RestoreNone
                    }

                    onPressedChanged: {
                        if (pressed) {
                            dragAddress = airPodsTrayApp.deviceInfo.bluetoothAddress
                        } else {
                            if (visible && dragAddress === airPodsTrayApp.deviceInfo.bluetoothAddress)
                                airPodsTrayApp.setAdaptiveNoiseLevel(value)
                            dragAddress = ""
                        }
                    }
                    onMoved: if (!pressed) airPodsTrayApp.setAdaptiveNoiseLevel(value)

                    Label {
                        id: levelLabel
                        text: qsTr("Adaptive Noise Level: ") + parent.value
                        anchors.top: parent.bottom
                    }
                }

                Switch {
                    visible: airPodsTrayApp.airpodsConnected && airPodsTrayApp.deviceInfo.adaptiveSupported
                    text: qsTr("Conversational Awareness")
                    checked: airPodsTrayApp.deviceInfo.conversationalAwareness
                    onToggled: airPodsTrayApp.setConversationalAwareness(checked)
                }

                Label {
                    visible: airPodsTrayApp.airpodsConnected && airPodsTrayApp.deviceInfo.hearingAidReported
                    text: airPodsTrayApp.deviceInfo.hearingAidEnabled ? qsTr("Hearing Aid · On") : qsTr("Hearing Aid · Off")
                }
            }

            RoundButton {
                parent: mainScroll
                anchors.top: parent.top
                anchors.right: parent.right
                anchors.margins: 10
                font.family: iconFont.name
                font.pixelSize: 18
                text: "\uf958"
                Accessible.name: qsTr("Settings")
                onClicked: stackView.push(settingsPage)
            }
        }
    }

    Component {
        id: settingsPage
        Page {
            id: settingsPageItem
            title: qsTr("Settings")

            ScrollView {
                id: settingsScroll
                anchors.fill: parent
                contentWidth: settingsColumn.width
                contentHeight: settingsColumn.implicitHeight

                Column {
                    id: settingsColumn
                    width: Math.max(implicitWidth, settingsScroll.availableWidth)
                    spacing: 20
                    padding: 20

                    Label {
                        text: qsTr("Settings")
                        font.pixelSize: 24
                        // center the label
                        anchors.horizontalCenter: parent.horizontalCenter
                    }

                    Column {
                        spacing: 5 // Small gap between label and ComboBox

                        Label {
                            text: qsTr("Pause Behavior When Removing AirPods:")
                        }

                        ComboBox {
                            width: parent.width // Ensures full width
                            model: [qsTr("One Removed"), qsTr("Both Removed"), qsTr("Never")]
                            currentIndex: airPodsTrayApp.earDetectionBehavior
                            onActivated: airPodsTrayApp.earDetectionBehavior = currentIndex
                        }
                    }

                    Switch {
                        text: qsTr("Auto-Start on Login")
                        checked: airPodsTrayApp.autoStartManager.autoStartEnabled
                        onCheckedChanged: airPodsTrayApp.autoStartManager.autoStartEnabled = checked
                    }

                    Switch {
                        text: qsTr("Enable System Notifications")
                        checked: airPodsTrayApp.notificationsEnabled
                        onCheckedChanged: airPodsTrayApp.notificationsEnabled = checked
                    }

                    Switch {
                        visible: airPodsTrayApp.airpodsConnected && airPodsTrayApp.deviceInfo.oneBudANCSupported
                        text: qsTr("One Bud ANC Mode")
                        checked: airPodsTrayApp.deviceInfo.oneBudANCMode
                        onToggled: airPodsTrayApp.setOneBudANCMode(checked)

                        ToolTip {
                            visible: parent.hovered
                            text: qsTr("Enable ANC when using one AirPod\n(More noise reduction, but uses more battery)")
                            delay: 500
                        }
                    }

                    Repeater {
                        id: playback
                        readonly property var timing: [qsTr("Default"), qsTr("Slower"), qsTr("Slowest")]
                        readonly property var duration: [qsTr("Default"), qsTr("Longer"), qsTr("Longest")]
                        model: airPodsTrayApp.airpodsConnected ? [
                            { key: DeviceInfo.PersonalizedVolume, label: qsTr("Personalized Volume") },
                            { key: DeviceInfo.AllowOff, label: qsTr("Allow Off Listening Mode") },
                            { key: DeviceInfo.SleepDetection, label: qsTr("Sleep Detection") },
                            { key: DeviceInfo.PressSpeed, label: qsTr("Press Speed"), choices: timing },
                            { key: DeviceInfo.HoldDuration, label: qsTr("Hold Duration"), choices: timing },
                            { key: DeviceInfo.SwipeVolume, label: qsTr("Swipe for Volume") },
                            { key: DeviceInfo.SwipeDuration, label: qsTr("Volume Swipe Duration"), choices: duration }
                        ] : []
                        delegate: Column {
                            id: setting
                            required property var modelData
                            readonly property var reported: airPodsTrayApp.deviceInfo.playbackSettings[String(modelData.key)]
                            visible: reported !== undefined
                            spacing: 5
                            Label { text: setting.modelData.label }
                            SegmentedControl {
                                Accessible.name: setting.modelData.label
                                model: setting.modelData.choices || [qsTr("Off"), qsTr("On")]
                                currentIndex: setting.reported === undefined ? -1
                                              : setting.modelData.choices ? setting.reported : 2 - setting.reported
                                onActivated: index => airPodsTrayApp.setPlaybackSetting(
                                    setting.modelData.key, setting.modelData.choices ? index : 2 - index)
                            }
                        }
                    }

                    Row {
                        spacing: 5
                        Label {
                            text: qsTr("Bluetooth Retry Attempts:")
                            anchors.verticalCenter: parent.verticalCenter
                        }
                        SpinBox {
                            from: 1
                            to: 10
                            value: airPodsTrayApp.retryAttempts
                            onValueChanged: airPodsTrayApp.retryAttempts = value
                        }
                    }

                    Row {
                        spacing: 10
                        visible: airPodsTrayApp.airpodsConnected

                        TextField {
                            id: newNameField
                            placeholderText: airPodsTrayApp.deviceInfo.deviceName
                            maximumLength: 32
                        }

                        Button {
                            text: qsTr("Rename")
                            onClicked: airPodsTrayApp.renameAirPods(newNameField.text)
                        }
                    }

                    Button {
                        text: qsTr("Show Magic Cloud Keys QR")
                        onClicked: keysQrDialog.show()
                    }

                    KeysQRDialog {
                        id: keysQrDialog
                        encKey: airPodsTrayApp.deviceInfo.magicAccEncKey
                        irk: airPodsTrayApp.deviceInfo.magicAccIRK
                    }
                }
            }

            // Floating back button
            RoundButton {
                anchors.top: parent.top
                anchors.left: parent.left
                anchors.margins: 10
                font.family: iconFont.name
                font.pixelSize: 18
                text: "\uecb1" // U+ECB1
                onClicked: stackView.pop()
            }
        }
    }
}
