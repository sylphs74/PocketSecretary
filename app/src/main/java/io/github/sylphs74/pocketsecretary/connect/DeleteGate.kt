package io.github.sylphs74.pocketsecretary.connect

/**
 * 削除の操作の見張り。AI が削除を頼んでも、すぐには実行しない。
 * 1. 最初の依頼（confirmed なし）は「確認待ち」として登録し、AI にはユーザーへ確認するよう返す。
 * 2. そのあとにユーザーが発言し、AI が同じ操作を confirmed:true で頼み直したときだけ実行してよい。
 * ユーザーの返事を挟まない削除（同じ返答の中での頼み直し・定期実行など人がいない場面）はできない。
 */
class DeleteGate(private val clock: () -> Long = System::currentTimeMillis) {
    private val pending = HashMap<String, Long>()
    private var lastUserAt = 0L

    /** ユーザーが会話で発言した。 */
    @Synchronized
    fun userSpoke() {
        lastUserAt = clock()
    }

    /** 実行してよいか。だめなら確認待ちとして登録（または登録のまま）にして false。 */
    @Synchronized
    fun allow(key: String, confirmed: Boolean): Boolean {
        val now = clock()
        pending.entries.removeAll { now - it.value > TTL_MS }
        val at = pending[key]
        if (confirmed && at != null && lastUserAt > at) {
            pending.remove(key)
            return true
        }
        // 確認前の依頼・確認待ちが無いのに確認済みとした依頼は、ここから確認待ちにする
        if (at == null || !confirmed) pending[key] = now
        return false
    }

    companion object {
        /** 確認待ちの有効期限。 */
        const val TTL_MS = 10 * 60_000L

        private val DESTRUCTIVE_WORDS = setOf("delete", "remove", "destroy", "trash", "purge", "erase", "del", "rm")

        /** 名前から削除の操作を見分ける（delete_page・removeItem・Trash-File など。単語単位で見る）。 */
        fun isDestructiveName(name: String): Boolean =
            name.replace(Regex("([a-z0-9])([A-Z])"), "\$1 \$2").lowercase()
                .split(Regex("[^a-z0-9]+")).any { it in DESTRUCTIVE_WORDS }

        /** 操作と引数から、同じ削除かを見分けるキーを作る（confirmed は除き、引数の順番によらない）。 */
        fun key(connector: String, op: String, args: Map<String, String>): String =
            "$connector/$op?" + args.filterKeys { it != "confirmed" }.toSortedMap().entries.joinToString("&") { "${it.key}=${it.value}" }
    }
}
