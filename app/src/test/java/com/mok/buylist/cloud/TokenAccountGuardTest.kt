package com.mok.buylist.cloud

import org.junit.Assert.*
import org.junit.Test
import java.util.Base64

class TokenAccountGuardTest {
    private fun token(claims: String): String =
        "header." + Base64.getUrlEncoder().withoutPadding().encodeToString(claims.toByteArray(Charsets.UTF_8)) + ".signature"

    @Test fun tokenSubjectMustMatchInitiatingAccount() {
        val accountA = token("""{"sub":"account-a","role":"authenticated"}""")
        assertTrue(tokenBelongsToAccount(accountA, "account-a"))
        assertFalse(tokenBelongsToAccount(accountA, "account-b"))
        assertFalse(tokenBelongsToAccount(accountA, ""))
        assertFalse(tokenBelongsToAccount(token("""{"user_metadata":{"sub":"account-a"}}"""), "account-a"))
        assertFalse(tokenBelongsToAccount("not-a-token", "account-a"))
    }
}
