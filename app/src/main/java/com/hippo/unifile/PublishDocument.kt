package com.hippo.unifile

import android.content.Context
import android.net.Uri
import java.io.File
import java.security.MessageDigest

// A single CREATE_DOCUMENT grant gives us no sibling or atomic replacement. Refuse to
// truncate an old backup even if a provider returns it instead of a new document.
internal fun publishDocument(context: Context, uri: Uri, snapshot: File) {
    check(snapshot.isFile && snapshot.length() > 0)
    val resolver = context.contentResolver
    if (uri.scheme != "file" || File(requireNotNull(uri.path)).exists()) {
        requireNotNull(resolver.openFileDescriptor(uri, "r")).use { descriptor ->
            check(descriptor.statSize <= 0)
            android.os.ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { check(it.read() == -1) }
        }
    }
    val digest = MessageDigest.getInstance("SHA-256")
    snapshot.inputStream().use { input ->
        java.security.DigestInputStream(input, digest).use { source ->
            requireNotNull(resolver.openOutputStream(uri, "wt")).use { source.copyTo(it) }
        }
    }
    val expected = digest.digest()
    requireNotNull(resolver.openInputStream(uri)).use { input ->
        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
        while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            digest.update(buffer, 0, n)
        }
    }
    check(expected.contentEquals(digest.digest())) { "Document verification failed" }
}
