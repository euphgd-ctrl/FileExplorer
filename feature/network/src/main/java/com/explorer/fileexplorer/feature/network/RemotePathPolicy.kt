package com.explorer.fileexplorer.feature.network

/**
 * Parent of a remote path inside a connection, or null at the connection root ("/").
 * "/share/photos" -> "/share", "/share" -> "/", "/" -> null.
 */
internal fun remoteParentPath(path: String): String? {
    val trimmed = path.trim('/')
    if (trimmed.isEmpty()) return null
    return "/" + trimmed.substringBeforeLast('/', "")
}
