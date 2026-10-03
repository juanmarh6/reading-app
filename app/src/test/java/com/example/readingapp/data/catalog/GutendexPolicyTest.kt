package com.example.readingapp.data.catalog

import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Regression tests for the production transport policy: the Gutendex adapter must
 * be restricted to the API host and Project Gutenberg download/cover hosts over
 * HTTPS on port 443, failing closed for anything else.
 */
class GutendexPolicyTest {
    private val policy = GutendexCatalog.POLICY

    @Test fun allowsApiAndGutenbergHosts() {
        assertNull(policy.reject("https://gutendex.com/books?search=dracula"))
        assertNull(policy.reject("https://gutendex.com/books/345"))
        assertNull(policy.reject("https://www.gutenberg.org/ebooks/345.epub3.images"))
        assertNull(policy.reject("https://www.gutenberg.org/cache/epub/345/pg345.cover.medium.jpg"))
        assertNull(policy.reject("https://gutenberg.org/files/345/345-0.txt"))
    }

    @Test fun rejectsForeignHost() {
        assertNotNull(policy.reject("https://evil.example.com/345.epub"))
        assertNotNull(policy.reject("https://mirror.gutenberg-cdn.net/345.epub"))
    }

    @Test fun rejectsPlainHttpAndCredentials() {
        assertNotNull(policy.reject("http://gutendex.com/books"))
        assertNotNull(policy.reject("https://user:pass@gutendex.com/books"))
    }

    @Test fun rejectsNonStandardPorts() {
        assertNotNull(policy.reject("https://gutendex.com:8443/books"))
        assertNotNull(policy.reject("https://www.gutenberg.org:8080/345.epub"))
        assertNotNull(policy.reject("https://www.gutenberg.org:80/345.epub"))
    }
}
