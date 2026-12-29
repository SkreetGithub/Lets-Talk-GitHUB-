package com.upappllc.lettalk

import com.upappllc.lettalk.call.NewWords
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** What goes to the translation service when the recognizer changes its mind. No call, no server. */
class NewWordsTest {
    private fun check(sent: String, now: String, want: String) = assertEquals("sent \"$sent\", now \"$now\"", want, NewWords.of(sent, now))

    @Test
    fun onlyNewWords() {
        check("", "hello there", "hello there")
        check("hello", "hello there", "there")
        check("hello there", "Hello, there.", "")
        check("I went to the stork", "I went to the store yesterday", "store yesterday")
        check("one two three", "one two", "")
        check("dont go", "Don't go home", "home")
        check("hell", "hello there", "hello there")                    // half a word was sent: the whole one goes out
        check("今日は", "今日は、元気です", "元気です")
        check("안녕하세요 엄마", "안녕하세요, 엄마 보고 싶어요", "보고 싶어요")
        check("كيف حالك", "كيف حالك؟ أنا بخير", "أنا بخير")
        check("मैं ठीक हूँ", "मैं ठीक हूँ। आप कैसे हैं", "आप कैसे हैं")
    }

    /** A minute of talk, and the recognizer changes a word at the start of it. */
    @Test
    fun aChangeFarBackIsNotSentAgain() {
        val talk = "hi mom how are you doing today I wanted to tell you about the new apartment it has two bedrooms and a small kitchen"
        check(talk, talk.replace("hi mom", "Hi, Tom") + " come and see it", "come and see it")
        check(talk, talk.replace("hi mom", "hi my mom") + " come and see it", "come and see it")           // one word more
        check(talk, talk.replace("two bedrooms", "2 bedrooms").replace("how are", "how're") + " come", "come")  // one word less
        check(talk, talk.replace("hi mom", "hi Tom"), "")
        // Changed at the start AND at the end: the last few words again, not the whole minute.
        val both = NewWords.of(talk, talk.replace("hi mom", "hi Tom").replace("small kitchen", "small chicken") + " come")
        assertTrue(both, both.endsWith("small chicken come") && both.split(" ").size <= 9)
    }

    /** Some recognizers begin a new text after a pause without saying so. Nothing of it may be lost. */
    @Test
    fun aNewTextIsSentWhole() {
        val talk = "hi mom how are you doing today I wanted to tell you about the new apartment"
        check(talk, "please send me that recipe", "please send me that recipe")
        check(talk, "hi grandpa said he is feeling much better now and the doctor told him to walk every single day",
            "hi grandpa said he is feeling much better now and the doctor told him to walk every single day")
    }

    /** Ten minutes of talk with a changed word after every pause: the letters sent, against the letters spoken. */
    @Test
    fun aLongTalkIsPaidForOnce() {
        val lines = listOf("hi mom how are you doing today", "I wanted to tell you about the new apartment", "it has two bedrooms and a small kitchen",
            "the kids start school on Monday and they are really excited about it", "can you come visit us in the spring",
            "grandpa said he is feeling much better now", "what are you cooking for dinner tonight", "I love you and I will call you again tomorrow")
        for (whichWord in listOf("last" to { n: Int -> n - 2 }, "first" to { n: Int -> n % 5 })) {
            var spoken = 0; var sent = 0; var before = ""
            fun send(text: String) { sent += NewWords.of(before, text).length; before = text }
            repeat(20) {
                val heard = ArrayList<String>(); before = ""                // the recognizer starts again about every minute
                for (line in lines) {
                    heard += line.split(" "); spoken += line.length + 1
                    send(heard.joinToString(" "))
                    val i = whichWord.second(heard.size); heard[i] = heard[i] + "s"
                    send(heard.joinToString(" "))
                }
            }
            assertTrue("a changed word near the ${whichWord.first}: $sent letters sent for $spoken spoken", sent < spoken * 1.5)
            println("NEWWORDS ${whichWord.first}: $sent sent, $spoken spoken")
        }
    }
}
