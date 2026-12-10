package app.spotygram

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ServiceAccessTest {
    private val ownPackage = "pt.ginjeira.mlib"
    private val ownUid = 10123
    private val systemUid = 1000
    private val trustedPackages =
        setOf("com.google.android.projection.gearhead", "com.android.car")

    private fun access(
        packageName: String = "com.thirdparty.app",
        uid: Int = 10456,
        isTrusted: Boolean = false,
    ) =
        controllerAccess(
            packageName = packageName,
            uid = uid,
            isTrusted = isTrusted,
            ownPackage = ownPackage,
            ownUid = ownUid,
            systemUid = systemUid,
            trustedPackages = trustedPackages,
        )

    @Test
    fun carHostPackagesAreRecognized() {
        assertTrue(isCarHostPackage("com.google.android.projection.gearhead"))
        assertTrue(isCarHostPackage("com.google.android.gms.car"))
        assertTrue(isCarHostPackage("com.google.android.apps.automotive"))
        assertTrue(isCarHostPackage("com.android.car"))
    }

    @Test
    fun nonCarHostPackagesAreNotRecognized() {
        assertFalse(isCarHostPackage("com.android.systemui"))
        assertFalse(isCarHostPackage("com.android.bluetooth"))
        assertFalse(isCarHostPackage(ownPackage))
        assertFalse(isCarHostPackage("com.thirdparty.app"))
    }

    @Test
    fun carHostAllowlistMatchesProjectionPolicy() {
        assertTrue(CAR_HOST_PACKAGES.containsAll(trustedPackages))
    }

    @Test
    fun ownPackageGetsFullAccess() {
        assertEquals(ControllerAccess.FULL, access(packageName = ownPackage, uid = 10999))
    }

    @Test
    fun ownUidGetsFullAccess() {
        assertEquals(ControllerAccess.FULL, access(packageName = "com.other", uid = ownUid))
    }

    @Test
    fun systemUidGetsFullAccess() {
        assertEquals(ControllerAccess.FULL, access(packageName = "com.other", uid = systemUid))
    }

    @Test
    fun allowlistedProjectionPackageGetsFullAccess() {
        assertEquals(
            ControllerAccess.FULL,
            access(packageName = "com.google.android.projection.gearhead"),
        )
    }

    @Test
    fun trustedNonAllowlistedPackageGetsLimitedAccess() {
        assertEquals(
            ControllerAccess.LIMITED,
            access(packageName = "com.other.media", isTrusted = true),
        )
    }

    @Test
    fun untrustedNonAllowlistedPackageIsRejected() {
        assertEquals(ControllerAccess.REJECT, access(packageName = "com.other.media"))
    }

    @Test
    fun syntheticLegacyControllerIdentityIsRejectedByPolicy() {
        assertEquals(
            ControllerAccess.REJECT,
            access(
                packageName = "android.media.session.MediaController",
                uid = -1,
                isTrusted = false,
            ),
        )
    }

    @Test
    fun syntheticLegacyControllerIdentityMayBindWhenLegacy() {
        val access =
            access(
                packageName = "android.media.session.MediaController",
                uid = -1,
                isTrusted = false,
            )
        assertEquals(ControllerAccess.REJECT, access)
        assertTrue(mayBind(legacyBind = true, access = access))
    }

    @Test
    fun syntheticLegacyControllerIdentityMayNotBindWhenModern() {
        val access =
            access(
                packageName = "android.media.session.MediaController",
                uid = -1,
                isTrusted = false,
            )
        assertEquals(ControllerAccess.REJECT, access)
        assertFalse(mayBind(legacyBind = false, access = access))
    }

    @Test
    fun legacyBindIsAllowedEvenWhenAccessIsRejected() {
        assertTrue(mayBind(legacyBind = true, access = ControllerAccess.REJECT))
    }

    @Test
    fun nonLegacyBindIsRejectedWhenAccessIsRejected() {
        assertFalse(mayBind(legacyBind = false, access = ControllerAccess.REJECT))
    }

    @Test
    fun nonLegacyBindIsAllowedForFullAccess() {
        assertTrue(mayBind(legacyBind = false, access = ControllerAccess.FULL))
    }

    @Test
    fun nonLegacyBindIsAllowedForLimitedAccess() {
        assertTrue(mayBind(legacyBind = false, access = ControllerAccess.LIMITED))
    }
}
