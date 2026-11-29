package com.tvbrowser.auth

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CredentialStoreTest {

    private class InMemoryStorage : CredentialStorage {
        val map = LinkedHashMap<String, String>()
        override fun getString(key: String): String? = map[key]
        override fun putString(key: String, value: String?) {
            if (value == null) map.remove(key) else map[key] = value
        }
        override fun getAllKeys(): Set<String> = map.keys.toSet()
    }

    private class PrefixCipher : CredentialCipher {
        override fun encrypt(plainText: String): String = "ENC:$plainText"
        override fun decrypt(cipherText: String): String? =
            if (cipherText.startsWith("ENC:")) cipherText.removePrefix("ENC:") else null
    }

    @Test
    fun `saves and loads credential with special characters`() {
        val storage = InMemoryStorage()
        val store = CredentialStore(storage, PrefixCipher())

        assertTrue(store.saveCredential("UB1818.com:443", "user:a|b", "p@ss|word:1\n2", 123456L))
        val cred = store.getCredential("ub1818.com")
        assertNotNull(cred)
        assertEquals("ub1818.com", cred!!.host)
        assertEquals("user:a|b", cred.username)
        assertEquals("p@ss|word:1\n2", cred.password)
        assertEquals(123456L, cred.updatedAt)
        assertTrue(storage.map["cred_ub1818.com"]!!.startsWith("ENC:"))
    }

    @Test
    fun `detects different credentials and ignores blank password`() {
        val store = CredentialStore(InMemoryStorage(), PrefixCipher())
        assertFalse(store.saveCredential("example.com", "alice", ""))
        assertFalse(store.hasDifferentCredential("example.com", "alice", ""))

        assertTrue(store.hasDifferentCredential("example.com", "alice", "secret1"))
        store.saveCredential("example.com", "alice", "secret1")

        assertFalse(store.hasDifferentCredential("example.com", "alice", "secret1"))
        assertTrue(store.hasDifferentCredential("example.com", "alice", "secret2"))
        assertTrue(store.hasDifferentCredential("example.com", "bob", "secret1"))
    }

    @Test
    fun `removes and clears credentials`() {
        val store = CredentialStore(InMemoryStorage(), PrefixCipher())
        store.saveCredential("a.com", "u1", "p1")
        store.saveCredential("b.com", "u2", "p2")

        store.removeCredential("a.com")
        assertNull(store.getCredential("a.com"))
        assertNotNull(store.getCredential("b.com"))

        store.clearAll()
        assertNull(store.getCredential("b.com"))
    }
}
