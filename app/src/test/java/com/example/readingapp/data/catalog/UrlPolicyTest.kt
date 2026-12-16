package com.example.readingapp.data.catalog

import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class UrlPolicyTest {
    private val policy = UrlPolicy(allowedSchemes = setOf("https"), allowedHosts = setOf("gutendex.com", "www.gutenberg.org"))

    @Test fun allowsHttpsOnAllowedHosts() {
        assertNull(policy.reject("https://gutendex.com/books"))
        assertNull(policy.reject("https://www.gutenberg.org/ebooks/345.epub3.images"))
    }

    @Test fun rejectsPlainHttp() {
        assertNotNull(policy.reject("http://gutendex.com/books"))
    }

    @Test fun rejectsDisallowedHost() {
        assertNotNull(policy.reject("https://evil.example.com/x"))
    }

    @Test fun rejectsCredentialsInUrl() {
        assertNotNull(policy.reject("https://user:pass@gutendex.com/x"))
    }

    @Test fun rejectsNonHttpScheme() {
        assertNotNull(policy.reject("file:///etc/passwd"))
        assertNotNull(policy.reject("ftp://gutendex.com/x"))
    }

    @Test fun rejectsMalformedUrl() {
        assertNotNull(policy.reject("not a url"))
    }

    @Test fun rejectsUnexpectedPortWhenRestricted() {
        val strict = UrlPolicy(allowedSchemes = setOf("https"), allowedHosts = setOf("gutendex.com"), allowedPorts = setOf(443))
        assertNotNull(strict.reject("https://gutendex.com:8443/books"))
        assertNotNull(strict.reject("https://gutendex.com:80/books"))
    }

    @Test fun allowsConfiguredPortWithOrWithoutExplicitPort() {
        val strict = UrlPolicy(allowedSchemes = setOf("https"), allowedHosts = setOf("gutendex.com"), allowedPorts = setOf(443))
        assertNull(strict.reject("https://gutendex.com/books"))
        assertNull(strict.reject("https://gutendex.com:443/books"))
    }

    @Test fun nullPortAllowListAllowsAnyPort() {
        val anyPort = UrlPolicy(allowedSchemes = setOf("https"), allowedHosts = setOf("gutendex.com"), allowedPorts = null)
        assertNull(anyPort.reject("https://gutendex.com:8443/books"))
    }

    @Test fun allowedHostSuffixesMatchStrictSubdomainsOnly() {
        val cdnPolicy = UrlPolicy(
            allowedSchemes = setOf("https"),
            allowedHosts = setOf("libgen.vg"),
            allowedHostSuffixes = setOf(".booksdl.lc"),
            allowedPorts = setOf(443),
        )
        assertNull(cdnPolicy.reject("https://libgen.vg/index.php"))
        assertNull(cdnPolicy.reject("https://cdn5.booksdl.lc/get.php?md5=abc&key=123"))
        assertNotNull(cdnPolicy.reject("https://evilbooksdl.lc/get.php"))
        assertNotNull(cdnPolicy.reject("https://booksdl.lc.evil.com/get.php"))
        assertNotNull(cdnPolicy.reject("http://cdn5.booksdl.lc/get.php"))
    }
}
