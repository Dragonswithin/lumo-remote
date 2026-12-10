/**
 * Lists permitted firmware menu actions and confirmations. Immutable lookup data has no I/O or
 * persistence.
 */
package app.lumoremote

internal val tvActions =
    mapOf(
        "timers/blank_screen" to
            "Blank the screen? Audio keeps playing; any key brings the picture back.",
        "network/test_connection/test_connection" to "Run the TV's network connection test?",
        "network/test_connection/retest" to "Run the TV's network connection test again?",
        "system/reset_and_admin/service_reset" to
            "Reboot the TV? It is off the network for about a minute.",
        "picture/picture_mode_edit/delete_picture_mode" to
            "Delete the selected custom picture mode? Built-in modes cannot be deleted.",
        "picture/picture_mode_edit/reset_picture_mode" to
            "Reset the current picture mode to its default settings? Your changes to it are lost.",
    )
internal val barActions =
    mapOf(
        "system/speaker_test/automatic" to
            "Play the automatic speaker test? Tones play from each speaker in turn.",
        "system/speaker_test/left" to "Play a test tone from the left speaker?",
        "system/speaker_test/right" to "Play a test tone from the right speaker?",
        "system/speaker_test/subwoofer" to "Play a test tone from the subwoofer?",
        "audio/bluetooth_pair" to "Put the soundbar in Bluetooth pairing mode?",
        "system/subwoofer_pair" to "Start wireless subwoofer pairing?",
        "system/input_auto_detect" to
            "Run input auto-detect? The bar may switch to an input with a signal.",
        "system/program_remote/learn_volume_up" to
            ("Start learning another remote's Volume Up? Then aim that remote at the " +
                "soundbar and press its Volume Up button."),
        "system/program_remote/learn_volume_down" to
            ("Start learning another remote's Volume Down? Then aim that remote at the " +
                "soundbar and press its Volume Down button."),
        "system/program_remote/learn_volume_mute" to
            "Start learning another remote's Mute? Then aim that remote at the soundbar and press its Mute button.",
    )
internal val resetActions =
    mapOf(
        "system/reset_and_admin/factory_reset" to
            ("Factory reset the TV? This erases its Wi-Fi, pairing, apps sign-ins and " +
                "every setting. The remote stops working until you redo TV setup and pair " +
                "again. Type RESET to continue."),
        "system/reset_defaults" to
            ("Reset the soundbar to factory defaults? Its settings are erased, and it " +
                "may need network setup again. Type RESET to continue."),
    )
internal val namedActions =
    mapOf(
        "picture/picture_mode_edit/save_picture_mode" to
            "Name for the new picture mode (saves the current picture settings)"
    )
