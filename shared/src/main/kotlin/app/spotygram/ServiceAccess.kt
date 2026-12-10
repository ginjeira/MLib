package app.spotygram

/** Projection and automotive packages that act as an Android Auto / Automotive OS host. */
val CAR_HOST_PACKAGES =
    setOf(
        "com.google.android.projection.gearhead",
        "com.google.android.gms.car",
        "com.google.android.apps.automotive",
        "com.android.car",
    )

fun isCarHostPackage(packageName: String): Boolean = packageName in CAR_HOST_PACKAGES

/** Authorization level for MLib's exported media library service. */
enum class ControllerAccess {
    /** Full library browsing and playback (MLib itself, the Android system, projection hosts). */
    FULL,

    /** Transport controls only; no library browsing (other trusted media controllers). */
    LIMITED,

    /** Not allowed to connect. */
    REJECT,
}

/**
 * Decides how a controller may use the exported service.
 *
 * `isTrusted` alone must not grant library access: the service is exported for Android Auto,
 * so any installed app can attempt to bind. MLib itself, the Android system and the explicit
 * projection/automotive allowlist get full access; other controllers trusted for media control
 * get transport-only access; everything else is rejected.
 */
fun controllerAccess(
    packageName: String,
    uid: Int,
    isTrusted: Boolean,
    ownPackage: String,
    ownUid: Int,
    systemUid: Int,
    trustedPackages: Set<String>,
): ControllerAccess =
    when {
        packageName == ownPackage || uid == ownUid || uid == systemUid ||
            packageName in trustedPackages -> ControllerAccess.FULL
        isTrusted -> ControllerAccess.LIMITED
        else -> ControllerAccess.REJECT
    }

/**
 * Media3 calls `MediaSessionService.onGetSession` from `onBind()` with a synthetic legacy
 * controller before the real remote package/UID are known. Legacy `MediaBrowserService` binds
 * (the path Android Auto uses) must therefore be allowed; the real authorization happens in
 * `onConnect`, which receives the actual package and UID.
 */
fun mayBind(legacyBind: Boolean, access: ControllerAccess): Boolean =
    legacyBind || access != ControllerAccess.REJECT
