/**
 * Copyright (C) 2026 Peter Paul Bakker, Stokpop Software Solutions
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package nl.stokpop.typemapper.analyzer

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.lang.System.Logger
import java.nio.channels.FileChannel
import java.nio.channels.FileLock
import java.nio.channels.OverlappingFileLockException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption.CREATE
import java.nio.file.StandardOpenOption.READ
import java.nio.file.StandardOpenOption.WRITE
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.FileAttribute
import java.nio.file.attribute.PosixFilePermission
import java.nio.file.attribute.PosixFilePermissions
import java.nio.file.attribute.UserPrincipal
import java.security.MessageDigest
import java.time.Duration

/**
 * The analysis engine as one self-contained jar, embedded in this library as a resource.
 *
 * The jar is a plain byte resource, so its classes are never visible on the classpath of a host
 * application and cannot shadow the host's own classes. It is extracted to a cache directory named
 * by its content hash and reused by later runs and other processes.
 *
 * The extracted jar is code that is executed with the caller's privileges, so the cache is only
 * trusted when it is safe:
 *
 * - the directories are owned by the current user, not writable by others and not symbolic links
 *   (checked where the file system has POSIX permissions; elsewhere the per-user temp directory
 *   protects them);
 * - a cached jar is only used when its SHA-256 equals that of the embedded resource;
 * - a jar is written to a temporary file in its own directory and renamed into place, so a partial
 *   jar is never visible under the final name;
 * - an existing jar is never overwritten.
 *
 * When the cache cannot be trusted the engine is extracted to a fresh private directory instead.
 * Without POSIX permissions the default is always a private directory per process, because the
 * ownership of a shared directory cannot be checked there.
 *
 * Lifecycle: a private copy exists from the moment the engine is created until [release] (called by
 * `IsolatedEngine.close`, after its classloader is closed, for the jars of that engine only). A shared cache jar is never
 * deleted by a running process; extraction removes cached engines of other versions that are older
 * than [staleAfter], and private directories orphaned by dead processes older than [orphanAfter].
 * An engine directory in use is never removed, however old: every engine holds a shared lock on
 * `in-use.lock` in its directory while it exists, and a sweep only removes a directory when it can take
 * that lock exclusively. The operating system releases the lock when a process dies.
 */
internal object EmbeddedEngine {

    private const val RESOURCE = "/ktm-engine/engine.jar"
    private const val STDLIB_RESOURCE = "/ktm-engine/stdlib.jar"
    private const val STDLIB_FILE = "stdlib.jar"
    private const val BUFFER_SIZE = 64 * 1024
    private const val HASH_LENGTH = 16
    private const val PRIVATE_PREFIX = "ktm-engine-private-"
    private val HASH_DIRECTORY = Regex("[0-9a-f]{$HASH_LENGTH}")

    /** Whether the default is a cache shared between processes. Off where ownership cannot be checked. */
    internal var sharedCacheByDefault: Boolean = hasPosixPermissions()

    /** Cached engines of other versions are removed after this time. */
    internal var staleAfter: Duration = Duration.ofDays(7)

    /** Private directories of processes that are gone are removed after this time. */
    internal var orphanAfter: Duration = Duration.ofDays(1)

    private const val LOCK_FILE = "in-use.lock"

    private val privateDirectories = mutableListOf<Path>()

    private class Hold(val channel: FileChannel, val lock: FileLock, var users: Int)

    private val holds = HashMap<Path, Hold>()

    @Volatile
    private var orphansSwept = false

    /** Directory that holds the extracted engines. Defaults to a per-user folder in the JVM's temp directory. */
    const val CACHE_PROPERTY = "typemapper.engine.cache"

    private val logger: Logger = System.getLogger(EmbeddedEngine::class.java.name)

    /** Returns a jar with the embedded engine, extracting it if needed, or null when none is embedded. */
    fun extract(): File? {
        val expectedDigest = openResource()?.use { digest(it) } ?: return null
        sweepOrphansOnce()
        return cachedEngine(expectedDigest) ?: privateCopyOrExplain()
    }

    private fun openResource(name: String = RESOURCE): InputStream? = EmbeddedEngine::class.java.getResourceAsStream(name)

    /** SHA-256 of the embedded standard library jar, or null when none is embedded. */
    private fun stdlibDigest(): String? = openResource(STDLIB_RESOURCE)?.use { digest(it) }

    /**
     * The standard library jar next to an engine jar, if there is one. Analysed code sees this jar and not the
     * engine jar, which bundles the compiler: the project must not be able to resolve those classes.
     */
    internal fun stdlibNextTo(engineJar: File): File? =
        engineJar.toPath().resolveSibling(STDLIB_FILE).takeIf { Files.isRegularFile(it, LinkOption.NOFOLLOW_LINKS) }?.toFile()

    private fun cachedEngine(expectedDigest: String): File? {
        val configured = System.getProperty(CACHE_PROPERTY)?.let { Path.of(it) }
        if (configured == null && !sharedCacheByDefault) {
            return null
        }
        val root = configured ?: Path.of(System.getProperty("java.io.tmpdir"), defaultCacheName(System.getProperty("user.name")))
        val directory = privateDirectory(root)?.let { privateDirectory(it.resolve(expectedDigest.take(HASH_LENGTH))) }
        if (directory == null) {
            if (configured != null) {
                warn("Ignoring $CACHE_PROPERTY=$configured: it is not a directory that only the current user can write to")
            }
            return null
        }
        val target = directory.resolve("engine.jar")
        val stdlibTarget = directory.resolve(STDLIB_FILE)
        val stdlibExpected = stdlibDigest()
        if (!Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
            publish(directory, target, RESOURCE)
        }
        if (stdlibExpected != null && !Files.exists(stdlibTarget, LinkOption.NOFOLLOW_LINKS)) {
            publish(directory, stdlibTarget, STDLIB_RESOURCE)
        }
        if (!acquireUse(directory)) {
            return null
        }
        val usable = target.toFile().takeIf {
            hasDigest(target, expectedDigest) && (stdlibExpected == null || hasDigest(stdlibTarget, stdlibExpected))
        }
        if (usable == null) {
            releaseUse(directory)
        } else {
            sweepStale(directory.parent, directory)
        }
        return usable
    }

    /**
     * Removes cached engines of other versions that are old and unused, only if they are named like one and are safe to touch.
     * The lock is checked before the safety check, because that check creates a probe file and so refreshes the directory's time.
     */
    private fun sweepStale(root: Path, keep: Path) {
        try {
            Files.newDirectoryStream(root).use { children ->
                for (child in children) {
                    if (child != keep && HASH_DIRECTORY.matches(child.fileName.toString()) && isOlderThan(child, staleAfter) && isUnused(child) && isPrivate(child)) {
                        deleteEngineDirectory(child)
                    }
                }
            }
        } catch (e: IOException) {
            // Cleaning up is best effort; a failure must never break an analysis.
        }
    }

    private fun sweepOrphansOnce() {
        if (!orphansSwept) {
            orphansSwept = true
            sweepOrphans(Path.of(System.getProperty("java.io.tmpdir")))
        }
    }

    /** Removes private engine directories in [temporary] that were left behind by processes that are gone. */
    internal fun sweepOrphans(temporary: Path) {
        try {
            Files.newDirectoryStream(temporary, "$PRIVATE_PREFIX*").use { children ->
                for (child in children) {
                    if (isOlderThan(child, orphanAfter) && ownedByCurrentUser(child) && isUnused(child)) {
                        deleteEngineDirectory(child)
                    }
                }
            }
        } catch (e: IOException) {
            // Best effort, as above.
        }
    }

    private fun isOlderThan(directory: Path, age: Duration): Boolean =
        Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS) &&
            Files.getLastModifiedTime(directory, LinkOption.NOFOLLOW_LINKS).toInstant().isBefore(java.time.Instant.now().minus(age))

    private fun ownedByCurrentUser(directory: Path): Boolean =
        !hasPosixPermissions() || Files.getOwner(directory, LinkOption.NOFOLLOW_LINKS) == ownerOfNewFileIn(directory.parent)

    /** Deletes the files of an engine directory and the directory, and nothing that is not a plain file. Returns whether it is gone. */
    private fun deleteEngineDirectory(directory: Path): Boolean =
        try {
            val entries = Files.newDirectoryStream(directory).use { it.toList() }
            if (entries.all { Files.isRegularFile(it, LinkOption.NOFOLLOW_LINKS) }) {
                entries.forEach { Files.deleteIfExists(it) }
                Files.deleteIfExists(directory)
                true
            } else {
                false
            }
        } catch (e: IOException) {
            // A locked or concurrently removed file: it is tried again by a later run.
            false
        }

    /** Writes [resource] to a temporary file next to [target] and renames it, so [target] is never partial. */
    private fun publish(directory: Path, target: Path, resource: String) {
        val temporary = Files.createTempFile(directory, "engine-", ".tmp")
        try {
            openResource(resource)?.use { stream -> Files.newOutputStream(temporary).use { stream.copyTo(it, BUFFER_SIZE) } }
            moveIntoPlace(temporary, target)
        } catch (e: IOException) {
            // Another process may have published first, or the disk may be full. The caller checks the
            // target and falls back to a private copy, so nothing is lost here.
        } finally {
            Files.deleteIfExists(temporary)
        }
    }

    private fun moveIntoPlace(source: Path, target: Path) {
        try {
            Files.move(source, target, StandardCopyOption.ATOMIC_MOVE)
        } catch (e: AtomicMoveNotSupportedException) {
            // Same directory, so this is a rename and never a copy; it fails if the target exists.
            Files.move(source, target)
        }
    }

    private fun privateCopyOrExplain(): File =
        try {
            privateCopy()
        } catch (e: IOException) {
            throw IllegalStateException(
                "Cannot extract the analysis engine: the temp directory (${System.getProperty("java.io.tmpdir")}) is not " +
                    "writable and no safe cache directory is available. Set -D$CACHE_PROPERTY=<a directory only the current " +
                    "user can write to>, or ship the engine jar as a file and set -D${IsolatedEngine.ENGINE_CLASSPATH_PROPERTY}=<that jar>.",
                e,
            )
        }

    private fun privateCopy(): File {
        val directory = Files.createTempDirectory(PRIVATE_PREFIX)
        synchronized(privateDirectories) { privateDirectories.add(directory) }
        acquireUse(directory)
        val target = directory.resolve("engine.jar")
        val stream = openResource() ?: throw IOException("The embedded engine is missing")
        stream.use { input -> Files.newOutputStream(target, StandardOpenOption.CREATE_NEW).use { input.copyTo(it, BUFFER_SIZE) } }
        openResource(STDLIB_RESOURCE)?.use { input ->
            Files.newOutputStream(directory.resolve(STDLIB_FILE), StandardOpenOption.CREATE_NEW).use { input.copyTo(it, BUFFER_SIZE) }
        }
        // Deleted in reverse order of registration: the jar first, then its directory.
        directory.toFile().deleteOnExit()
        target.toFile().deleteOnExit()
        return target.toFile()
    }

    /** The engine jars this process extracted to private directories and has not released. */
    internal fun privateCopies(): List<File> =
        synchronized(privateDirectories) { privateDirectories.map { it.resolve("engine.jar").toFile() } }

    /**
     * Deletes the private copies among [jars], and only those: another engine of this process may own the
     * others. The engine classloader must be closed first: on Windows a jar that is still open cannot be
     * deleted, and it is then left for a later sweep.
     */
    internal fun release(jars: List<File>) {
        val owned = jars.map { it.toPath().toAbsolutePath().normalize() }
        val directories = synchronized(privateDirectories) {
            privateDirectories.filter { it.resolve("engine.jar").toAbsolutePath().normalize() in owned }
                .also { privateDirectories.removeAll(it.toSet()) }
        }
        owned.forEach { it.parent?.let(::releaseUse) }
        // Closing the classloader does not close every handle on the jar (an open file descriptor remains on
        // Linux), so on Windows the delete can fail. Such a copy is left for a later orphan sweep.
        directories.forEach { deleteEngineDirectory(it) }
    }

    /**
     * Records that this process uses the engine in [directory], by holding a shared lock on its lock file,
     * so that no sweep removes it. Returns false if the lock cannot be taken, for example because a sweep
     * holds it at this moment; the caller then uses a private copy.
     */
    internal fun acquireUse(directory: Path): Boolean {
        val key = directory.toAbsolutePath().normalize()
        synchronized(holds) {
            holds[key]?.let {
                it.users++
                return true
            }
            return try {
                val channel = FileChannel.open(key.resolve(LOCK_FILE), CREATE, READ, WRITE)
                val lock = try {
                    channel.tryLock(0, Long.MAX_VALUE, true)
                } catch (e: IOException) {
                    channel.close()
                    throw e
                }
                if (lock == null) {
                    channel.close()
                    false
                } else {
                    holds[key] = Hold(channel, lock, 1)
                    true
                }
            } catch (e: IOException) {
                false
            } catch (e: OverlappingFileLockException) {
                false
            }
        }
    }

    internal fun releaseUse(directory: Path) {
        val key = directory.toAbsolutePath().normalize()
        synchronized(holds) {
            val hold = holds[key] ?: return
            if (--hold.users <= 0) {
                holds.remove(key)
                try {
                    hold.lock.release()
                } catch (e: IOException) {
                    // Closing the channel below releases it as well.
                } finally {
                    hold.channel.close()
                }
            }
        }
    }

    /** The engine directories this process holds. */
    internal fun inUse(): List<Path> = synchronized(holds) { holds.keys.toList() }

    /** Releases everything this process holds and deletes its private copies. For tests. */
    internal fun releaseAll() {
        val jars = inUse().map { it.resolve("engine.jar").toFile() }
        synchronized(holds) { holds.keys.toList() }.forEach { directory ->
            while (synchronized(holds) { directory in holds }) {
                releaseUse(directory)
            }
        }
        release(jars + privateCopies())
    }

    /** Whether no process holds the engine in [directory]: its lock can be taken exclusively. */
    private fun isUnused(directory: Path): Boolean {
        val key = directory.toAbsolutePath().normalize()
        if (synchronized(holds) { key in holds }) {
            return false
        }
        val lockFile = key.resolve(LOCK_FILE)
        if (!Files.exists(lockFile, LinkOption.NOFOLLOW_LINKS)) {
            return true
        }
        return try {
            FileChannel.open(lockFile, READ, WRITE).use { channel -> channel.tryLock()?.also { it.release() } != null }
        } catch (e: IOException) {
            false
        } catch (e: OverlappingFileLockException) {
            false
        }
    }

    /** Creates [directory] for the current user only if it does not exist, and returns it if it is safe to use. */
    private fun privateDirectory(directory: Path): Path? =
        try {
            if (!Files.exists(directory, LinkOption.NOFOLLOW_LINKS)) {
                try {
                    Files.createDirectories(directory, *ownerOnlyAttributes())
                } catch (e: FileAlreadyExistsException) {
                    // Created by a concurrent run; it is checked below like any existing directory.
                }
            }
            directory.takeIf { isPrivate(it) }
        } catch (e: IOException) {
            null
        }

    private fun isPrivate(directory: Path): Boolean {
        if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) {
            return false
        }
        if (!hasPosixPermissions()) {
            return true
        }
        val permissions = Files.getPosixFilePermissions(directory, LinkOption.NOFOLLOW_LINKS)
        return PosixFilePermission.GROUP_WRITE !in permissions &&
            PosixFilePermission.OTHERS_WRITE !in permissions &&
            Files.getOwner(directory, LinkOption.NOFOLLOW_LINKS) == ownerOfNewFileIn(directory)
    }

    private fun hasPosixPermissions(): Boolean = "posix" in FileSystems.getDefault().supportedFileAttributeViews()

    private fun ownerOnlyAttributes(): Array<FileAttribute<*>> =
        if (hasPosixPermissions()) {
            arrayOf(PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")))
        } else {
            emptyArray()
        }

    /**
     * The user as the file system sees it: the owner of a file this process creates, whatever its name is.
     * The probe is created in the directory being checked, so the check does not depend on the temp directory.
     */
    private fun ownerOfNewFileIn(directory: Path): UserPrincipal {
        val probe = Files.createTempFile(directory, "owner-", ".probe")
        try {
            return Files.getOwner(probe)
        } finally {
            Files.deleteIfExists(probe)
        }
    }

    private fun hasDigest(file: Path, expectedDigest: String): Boolean =
        Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) && Files.newInputStream(file).use { digest(it) } == expectedDigest

    private fun digest(stream: InputStream): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(BUFFER_SIZE)
        while (true) {
            val read = stream.read(buffer)
            if (read < 0) {
                break
            }
            digest.update(buffer, 0, read)
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun warn(message: String) {
        try {
            logger.log(Logger.Level.WARNING, message)
        } catch (e: RuntimeException) {
            // Logging is best effort and must never break an analysis.
        }
    }
}

/** Name of the default cache directory: one per user, so users on a shared host never share a directory. */
internal fun defaultCacheName(userName: String?): String =
    "kotlin-type-mapper-engine-" + (userName.orEmpty().replace(Regex("[^A-Za-z0-9._-]"), "_").ifEmpty { "user" })
