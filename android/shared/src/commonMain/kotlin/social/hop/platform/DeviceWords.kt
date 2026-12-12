package social.hop.platform

/**
 * What the app calls the device it runs on, for copy: "this phone" on Android, "this computer" on
 * the desktop. Use it where a sentence is about this device ("if you lose this phone", "kept on
 * this phone"); sentences about the network in general ("runs on your friends' phones") keep
 * their own wording.
 */
object DeviceWords {
    /** "phone" or "computer". */
    val noun: String get() = deviceNoun

    /** "this phone" / "this computer". */
    val thisDevice: String get() = "this $noun"

    /** "This phone" / "This computer", for the start of a sentence. */
    val thisDeviceCap: String get() = "This $noun"

    /** "your phone" / "your computer". */
    val yourDevice: String get() = "your $noun"

    /** "Your phone" / "Your computer", for the start of a sentence. */
    val yourDeviceCap: String get() = "Your $noun"
}

/** The device noun for [DeviceWords]: "phone" or "computer". */
internal expect val deviceNoun: String
