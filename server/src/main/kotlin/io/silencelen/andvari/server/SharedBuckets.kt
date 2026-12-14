package io.silencelen.andvari.server

/**
 * The buckets that two or more routes draw on together. A bucket's name is its budget in the limiter, and the
 * limiter resets and limits each call by that call's own window and limit, so two definitions under one name undo
 * each other's limits. Every name is therefore defined exactly once in the server (pinned by `RateBucketNamesTest`),
 * and routes that share a budget share one of these definitions.
 */
object SharedBuckets {
    /** `totp_verify` 5/min per device: turning two-step sign-in off (row 16) and an account deletion's code (row 31). */
    val TOTP_VERIFY = Bucket.devicePerMinute("totp_verify", 5)

    /** `device_link_poll` 60/min per IP: the new device's poll and reveal (rows 63 and 64). */
    val DEVICE_LINK_POLL = Bucket.ipPerMinute("device_link_poll", 60)

    /** `vault_destructive` 10/h per device: the log's `offer`, `delete` and `remove` (§10.5) and the rename (row 50). */
    val VAULT_DESTRUCTIVE = Bucket.devicePerHour("vault_destructive", 10)

    /** `recovery_commit` 5/min per IP: the kit's commit (row 33) and the assisted commit (row 72). */
    val RECOVERY_COMMIT = Bucket.ipPerMinute("recovery_commit", 5)

    /** `login` per IP at the configured rate: sign-in (row 10) and device-link pickup (row 66). */
    fun login(config: Config): Bucket = Bucket.ipPerMinute("login", config.loginRatePerMin)

    // The buckets per caller address that one route draws on alone, defined here so that [perCaller] can name them.
    val PRELOGIN = Bucket.ipPerMinute("prelogin", 10)
    val INSTANCE = Bucket.ipPerMinute("instance", 60)
    val RECOVERY_PUBKEY = Bucket.ipPerMinute("recovery_pubkey", 60)
    val CLIENT_POLICY = Bucket.ipPerMinute("client_policy", 60)
    val LINK_FETCH = Bucket.ipPerMinute("link_fetch", 30)
    val REGISTER = Bucket.ipPerHour("register", 10)
    val DEVICE_LINK_CLAIM = Bucket.ipPerMinute("device_link_claim", 10)
    val RECOVERY_VERIFY = Bucket.ipPerMinute("recovery_verify", 5)
    val SIGNUP_VERIFY = Bucket.ipPerHour("signup_verify", 20)
    val RECOVERY_REQUEST = Bucket.ipPerHour("recovery_request", 5)
    val RECOVERY_POLL = Bucket.ipPerMinute("recovery_poll", 60)
    val UPGRADE_COMMIT = Bucket.ipPerMinute("upgrade_commit", 5)

    /**
     * Every bucket kept per caller address ([BucketKey.IP]) on a server configured by [config]: the ones by which
     * [WideBuckets.of] finds a bucket's budget per /48 by its name. `WideBudgetSourceTest` fails when the sources define
     * one that has no such budget.
     */
    fun perCaller(config: Config): List<Bucket> = listOf(
        PRELOGIN, INSTANCE, RECOVERY_PUBKEY, CLIENT_POLICY, LINK_FETCH, REGISTER, DEVICE_LINK_CLAIM, RECOVERY_VERIFY, SIGNUP_VERIFY,
        RECOVERY_REQUEST, RECOVERY_POLL, UPGRADE_COMMIT, DEVICE_LINK_POLL, RECOVERY_COMMIT, login(config), END_SESSION_BUCKET,
        REFRESH_ADDRESS_BUCKET, SIGNUP_START_HOUR, SIGNUP_START_DAY, SIGNUP_START_CEILING, Assisted.VERIFY_BUCKET,
    )
}
