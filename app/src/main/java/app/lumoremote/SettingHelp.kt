/**
 * Looks up contextual firmware setting explanations for Compose. Pure in-memory presentation data
 * has no I/O, persistence or failure side effects. Unknown settings omit the help button.
 */
package app.lumoremote

private val explanations =
    mapOf(
        "tv_speakers" to
            "Whether the TV's built-in speakers play. Off sends sound only to the audio outputs " +
                "(your soundbar). Auto turns them off when the TV detects a soundbar over HDMI ARC; the " +
                "TV cannot detect a bar connected by optical cable.",
        "surround_sound" to
            "DTS TruSurround: virtual surround sound from the TV's built-in speakers. It does " +
                "nothing for the soundbar.",
        "volume_leveling" to
            "DTS TruVolume: evens out sudden jumps in loudness, such as loud adverts, on the TV's " +
                "own sound.",
        "volume_control_display" to "Shows the TV's volume bar on screen when the volume changes.",
        "digital_audio_out" to
            "The format the TV sends on its optical (digital) output. Auto or Bitstream passes " +
                "Dolby and DTS surround through for the soundbar to decode; PCM sends plain two-channel " +
                "sound the TV has already decoded.",
        "analog_audio_out" to
            "The TV's analog (headphone or RCA) output. Fixed sends a constant level for the " +
                "connected amplifier to control; Variable follows the TV's volume.",
        "balance" to "Shifts sound between the left and right built-in speakers.",
        "lip_sync" to
            "Delays the sound to match the picture when voices are out of step with lip movement.",
        "audio_mode" to
            "An equalizer preset for the TV's sound. The bands below boost or cut from bass (100 " +
                "Hz) to treble (10 kHz).",
        "picture/color_calibration/picture_mode" to
            "The picture mode these calibration settings change.",
        "picture_mode" to
            "A preset bundle of picture settings (brightness, color, motion and more). Changing a " +
                "setting below changes the current mode, marked with *.",
        "auto_brightness_control" to
            "Uses the TV's light sensor to dim the backlight in a dark room and brighten it in a " +
                "bright one.",
        "backlight" to
            "How bright the LED backlight shines: the overall light output, without changing black " +
                "or white levels.",
        "brightness" to
            "The black level: raises or lowers the darkest parts of the picture. Too high turns " +
                "blacks grey; too low hides shadow detail.",
        "contrast" to
            "The white level: how bright the brightest parts are. Too high loses detail in bright " +
                "areas.",
        "color" to "Color saturation: how intense colors look.",
        "tint" to "Shifts colors between green and red; mostly used to correct skin tones.",
        "sharpness" to
            "Adds edge enhancement. Higher values can add halos around edges; 0 shows the source as " +
                "it is.",
        "color_temperature" to
            "The tint of white: Cool is bluer, Warm is redder, Normal is in between.",
        "color_space" to
            "How the TV interprets the source's color signal. Leave it on Auto unless colors look " +
                "washed out or too dark.",
        "gamma" to
            "How quickly the picture brightens from black. Higher numbers look darker and deeper " +
                "(for a dark room); lower numbers look brighter (for a bright room).",
        "black_detail" to
            "Brightens dark areas to show more shadow detail, at the cost of deeper blacks.",
        "active_led_zones" to
            "Local dimming (Active Full Array): dims the backlight behind dark parts of the picture " +
                "for deeper blacks and better contrast.",
        "reduce_signal_noise" to
            "Smooths grain and static from low-quality sources; it can soften fine detail.",
        "reduce_block_noise" to
            "Smooths blocky compression artifacts in streamed or low-bitrate video; it can soften " +
                "fine detail.",
        "game_low_latency" to
            "Turns off processing that delays the picture, so games and a PC respond faster.",
        "film_mode" to
            "Detects movies shot at 24 frames per second and shows them with the right cadence.",
        "clear_action" to
            "Flashes the backlight between frames to make fast motion look sharper; it dims the " +
                "picture and can flicker.",
        "reduce_judder" to
            "Motion smoothing for film: adds in-between frames to cut stutter. Higher values look " +
                "smoother but more like video (the 'soap opera effect').",
        "reduce_motion_blur" to "Adds in-between frames to reduce blur in fast motion.",
        "lock_unlock_picture_mode" to
            "Stops the picture mode from being changed. The TV needs a System PIN for this, and " +
                "none is set.",
        "11_point_balance" to
            "Fine-tunes the color of grey at 11 brightness levels. It is meant for calibration with " +
                "a meter.",
        "color_tuner_table" to
            "Adjusts each color's hue, saturation and brightness separately. It is meant for " +
                "calibration with a meter.",
        "smpte_test_pattern" to "Shows SMPTE color bars for calibration.",
        "flat_test_pattern" to
            "Shows an even grey screen at the chosen brightness, for calibration or checking screen " +
                "uniformity.",
        "ramp_test_pattern" to
            "Shows a smooth gradient in the chosen color, for checking banding and calibration.",
        "uniformity_analyzer_test_pattern" to
            "Shows a pattern for checking that brightness is even across the screen.",
        "lut_selection_computer" to
            "A custom 3D color-correction table (3D LUT) loaded by calibration software, for the " +
                "Computer color temperature.",
        "lut_selection_cool" to
            "A custom 3D color-correction table (3D LUT) loaded by calibration software, for the " +
                "Cool color temperature.",
        "lut_selection_normal" to
            "A custom 3D color-correction table (3D LUT) loaded by calibration software, for the " +
                "Normal color temperature.",
        "hdmi_color" to
            "Full UHD Color lets this HDMI input accept full-bandwidth 4K signals (4K at 60 Hz with " +
                "HDR or full color). Turn it off if an older device shows no picture.",
        "aspect_ratio" to
            "How a picture that does not fill the screen is shown: Normal keeps its shape; the " +
                "others fill the screen by stretching or cropping it.",
        "power_mode" to
            "Quick Start keeps the TV on the network in standby, so it wakes in about 9 seconds and " +
                "this remote can turn it on. Eco Mode saves power, but then only the physical remote " +
                "can wake it (seen on this TV).",
        "power_indicator" to "The small light on the front of the TV while it is on.",
        "cec_function" to
            "HDMI-CEC lets connected devices control each other over HDMI, such as turning on " +
                "together or sharing one remote. HDMI ARC soundbars need it.",
        "device_discovery" to "Searches the HDMI inputs for CEC devices.",
        "automatic_time" to "Sets the TV's clock from the internet.",
        "store_demo" to "The retail store demo mode. Keep it Off at home.",
        "smart_interactivity" to
            "Viewing Data: when on, the TV reports what is on its screen to Vizio (see Privacy).",
        "limit_ad_tracking" to
            "When on, the TV's advertising ID is not used for personalized ads (see Privacy).",
        "ad_replacement" to
            "When on, Vizio may swap ads on live TV for targeted ones (see Privacy).",
        "service_reset" to "Restarts the TV, like unplugging it. Settings are kept.",
        "factory_reset" to
            "Erases all settings, apps and sign-ins, and the pairing with this remote, which then " +
                "needs setting up again.",
        "service_check" to "Checks for and installs TV software updates.",
        "cast_name" to "The name phones show for this TV when casting or using AirPlay.",
        "hide_input" to "Removes this input from the TV's input list.",
        "closed_captions_enabled" to "Shows subtitles on programs that carry captions.",
        "auto_power_off_timer" to
            "Not the same as Sleep: this turns the TV off only after 10 minutes with no signal on " +
                "the current input, such as when a connected computer stops sending video. Off keeps " +
                "the TV on with no signal.",
        "soundbar:sleep_timer" to "Turns the soundbar off after the chosen time.",
        "sleep_timer" to "Turns off after the chosen time.",
        "dhcp_mode" to
            "Gets a network address automatically from the router. The remote shows it but does not " +
                "change it.",
        "test_connection" to
            "Checks the network and internet connection and reports the download speed.",
        "hidden_network_info" to "Joins a Wi-Fi network that does not broadcast its name.",
        "manual_setup_info" to "A fixed network address instead of one from the router (DHCP).",
        "soundbar:trusurround" to
            "DTS TruSurround: virtual surround that widens the sound beyond the bar.",
        "soundbar:truvolume" to
            "DTS TruVolume: evens out sudden jumps in loudness, such as loud adverts.",
        "soundbar:eq" to "A sound preset for the bar. Direct turns its processing off.",
        "soundbar:subwoofer" to "The subwoofer's level relative to the bar.",
        "soundbar:system/speaker_test/automatic" to
            "Plays a test tone from each speaker in turn, so you can check they all work.",
        "soundbar:system/speaker_test/left" to
            "Plays a test tone from the bar's left speaker only.",
        "soundbar:system/speaker_test/right" to
            "Plays a test tone from the bar's right speaker only.",
        "soundbar:system/speaker_test/subwoofer" to
            "Plays a test tone from the subwoofer only, to check it is connected and working.",
        "soundbar:dhcp_mode" to
            "Gets a network address automatically from the router. Shown read-only.",
        "soundbar:network/manual_setup_info/dhcp" to
            "Gets a network address automatically from the router. Shown read-only.",
        "soundbar:cast_name" to "The name phones show for the soundbar when casting to it.",
        "soundbar:tos_accepted" to
            "Records that Google's Cast terms were accepted during setup. Read-only.",
        "soundbar:reset_defaults" to
            "Erases all the bar's settings, including its Wi-Fi. Afterwards it may need Set up a " +
                "soundbar again before this remote can reach it.",
        "soundbar:bluetooth_pair" to
            "Makes the bar discoverable for a few minutes, so a phone can pair with it over " +
                "Bluetooth.",
        "soundbar:input_auto_detect" to
            "Asks the bar to look for an input that is receiving sound and switch to it.",
        "soundbar:vizio_tv_remote" to
            "Lets the bar respond to a VIZIO TV remote's volume and mute buttons.",
        "soundbar:learn_volume_up" to
            "Teaches the bar another remote's Volume Up button: start this, then point that remote " +
                "at the bar and press the button.",
        "soundbar:learn_volume_down" to
            "Teaches the bar another remote's Volume Down button: start this, then point that " +
                "remote at the bar and press the button.",
        "soundbar:learn_volume_mute" to
            "Teaches the bar another remote's Mute button: start this, then point that remote at " +
                "the bar and press the button.",
        "soundbar:eco_power" to
            "Turns the bar off on its own after a while with no sound, to save power.",
        "soundbar:subwoofer_pair" to
            "Pairs the wireless subwoofer with the bar again if it stops playing.",
        "soundbar:google_privacy_policy" to
            "Records that Google's data-sharing opt-in was accepted during Chromecast setup. It is " +
                "read-only here; Google Home manages it.",
    )

internal fun settingHelp(device: String, folder: String, name: String): String? {
    val prefix = if (device == "soundbar") "soundbar:" else ""
    return explanations["$prefix$folder/$name"] ?: explanations["$prefix$name"]
}
