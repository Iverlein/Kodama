package io.github.iverlein.kodama.core

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class CodesTest {
    @Test
    fun findsTheCodeAndSkipsPhoneNumbers() {
        assertEquals("4821", Codes.codeIn("4821 is your verification code"))
        assertEquals("123456", Codes.codeIn("Ваш код: 123456. Никому не сообщайте"))
        assertEquals("7305", Codes.codeIn("+38267000111\nCode 7305"))
        assertNull(Codes.codeIn("Your order is on the way"))
        assertNull(Codes.codeIn("Call 123456789012"))
        assertNull(Codes.codeIn("Incoming call\n+1 714-555-0123"))
        assertNull(Codes.codeIn("(714) 555-0123"))
        assertNull(Codes.codeIn("+382 67 000 1112"))
        assertEquals("7305", Codes.codeIn("+1 714-555-0123\nCode 7305"))
    }
}
