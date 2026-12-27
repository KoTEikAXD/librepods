pragma ComponentBehavior: Bound

import QtQuick 2.15
import QtQuick.Controls 2.15

Control {
    id: root

    required property var model
    required property int currentIndex
    signal activated(int index)

    // Colors using system palette
    readonly property color backgroundColor: palette.light
    readonly property color selectedColor: palette.highlight
    readonly property color textColor: palette.buttonText
    readonly property color selectedTextColor: palette.highlightedText

    // System palette
    SystemPalette {
        id: palette
    }

    // Internal properties
    padding: 6
    implicitHeight: 32
    implicitWidth: implicitContentWidth + leftPadding + rightPadding

    // Set focus policy to enable keyboard navigation
    focusPolicy: Qt.StrongFocus
    activeFocusOnTab: true

    // Styling
    background: Rectangle {
        radius: height / 2
        color: root.backgroundColor
        border.width: root.activeFocus ? 1 : 0
        border.color: root.selectedColor
    }

    contentItem: Row {
        spacing: root.padding

        Repeater {
            model: root.model

            delegate: Button {
                id: segmentButton
                required property int index
                required property string modelData
                text: modelData
                height: root.availableHeight
                focusPolicy: Qt.NoFocus // Let the root control handle focus

                // Add explicit text color
                contentItem: Text {
                    text: segmentButton.text
                    font: segmentButton.font
                    color: root.currentIndex === segmentButton.index ? root.selectedTextColor : root.textColor
                    horizontalAlignment: Text.AlignHCenter
                    verticalAlignment: Text.AlignVCenter
                    leftPadding: 2
                    rightPadding: 2
                    elide: Text.ElideRight
                }

                background: Rectangle {
                    radius: height / 2
                    color: root.currentIndex === segmentButton.index ? root.selectedColor : "transparent"
                    border.width: 0

                    Behavior on color {
                        ColorAnimation {
                            duration: 600
                            easing.type: Easing.OutQuad
                        }
                    }
                }

                onClicked: root.activated(index)
            }
        }
    }

    // Handle key events for navigation
    Keys.onPressed: event => {
        let index = -1
        if (event.key === Qt.Key_Left) index = root.currentIndex - 1
        else if (event.key === Qt.Key_Right) index = root.currentIndex + 1
        else if (event.key === Qt.Key_Home) index = 0
        else if (event.key === Qt.Key_End) index = root.model.length - 1
        else if (event.key >= Qt.Key_1 && event.key <= Qt.Key_9) index = event.key - Qt.Key_1
        if (index >= 0 && index < root.model.length) {
            root.activated(index)
            event.accepted = true
        }
    }
}
