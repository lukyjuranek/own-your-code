package com.github.lukyjuranek.ownyourcode.services

import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.project.Project
import java.sql.Connection
import java.sql.DriverManager
import java.sql.Timestamp
import java.time.Instant

/**
 * Lightweight SQLite repository that persists generated prompts for the
 * "Build with AI" (AiBuilderPanel) tool window.
 *
 * Table schema
 * ─────────────────────────────────────────────────────
 *  id              INTEGER  PRIMARY KEY AUTOINCREMENT
 *  prompt          TEXT     NOT NULL
 *  generated_code  TEXT     (nullable)
 *  created_at      TEXT     ISO-8601 timestamp (UTC)
 * ─────────────────────────────────────────────────────
 *
 * The DB file lives in <project-dir>/.idea/ownyourcode-prompts.db
 * so it travels with the project but stays out of source control
 * (add *.db to .gitignore if desired).
 *
 * Usage
 * ──────
 *  val repo = project.service<PromptRepository>()
 *  val id   = repo.save(prompt = "...", generatedCode = null)
 *  val all  = repo.findAll()
 */
@Service(Service.Level.PROJECT)
class PromptRepository(project: Project) {

    companion object {
        private val log = logger<PromptRepository>()

        /** Convenience accessor identical to project.service<PromptRepository>(). */
        fun getInstance(project: Project): PromptRepository = project.service()
    }

    // ── DB file location ──────────────────────────────────────────────────

    private val dbPath: String = run {
        val ideaDir = project.basePath?.let { "$it/.idea" } ?: System.getProperty("java.io.tmpdir")
        "$ideaDir/ownyourcode-prompts.db"
    }

    // ── Schema ────────────────────────────────────────────────────────────

    private val DDL = """
        CREATE TABLE IF NOT EXISTS saved_prompts (
            id             INTEGER PRIMARY KEY AUTOINCREMENT,
            prompt         TEXT    NOT NULL,
            generated_code TEXT,
            created_at     TEXT    NOT NULL
        );
    """.trimIndent()

    // ── Connection helpers ────────────────────────────────────────────────

    init {
        // Load the JDBC driver once (bundled via Xerial SQLite-JDBC dependency)
        try {
            Class.forName("org.sqlite.JDBC")
        } catch (e: ClassNotFoundException) {
            log.error("SQLite JDBC driver not found — add 'org.xerial:sqlite-jdbc' to build.gradle", e)
        }
        ensureSchema()
    }

    private fun connect(): Connection =
        DriverManager.getConnection("jdbc:sqlite:$dbPath")

    private fun ensureSchema() {
        try {
            connect().use { conn ->
                conn.createStatement().use { stmt ->
                    stmt.execute(DDL)
                }
            }
        } catch (e: Exception) {
            log.error("Failed to initialise SQLite schema at $dbPath", e)
        }
    }

    // ── Public API ────────────────────────────────────────────────────────

    data class SavedPrompt(
        val id: Long,
        val prompt: String,
        val generatedCode: String?,
        val createdAt: String,
    )

    /**
     * Persist a prompt (and optional generated code) and return the new row id.
     * Returns -1 if the insert failed.
     */
    fun save(prompt: String, generatedCode: String?): Long {
        require(prompt.isNotBlank()) { "prompt must not be blank" }

        val sql = "INSERT INTO saved_prompts (prompt, generated_code, created_at) VALUES (?, ?, ?)"
        return try {
            connect().use { conn ->
                conn.prepareStatement(sql).use { ps ->
                    ps.setString(1, prompt)
                    ps.setString(2, generatedCode?.takeIf { it.isNotBlank() })
                    ps.setString(3, Instant.now().toString())       // ISO-8601 UTC
                    ps.executeUpdate()
                    // Retrieve the auto-generated key
                    conn.createStatement().use { stmt ->
                        stmt.executeQuery("SELECT last_insert_rowid()").use { rs ->
                            if (rs.next()) rs.getLong(1) else -1L
                        }
                    }
                }
            }
        } catch (e: Exception) {
            log.error("Failed to save prompt", e)
            -1L
        }
    }

    /** Return all saved prompts, newest first. */
    fun findAll(): List<SavedPrompt> {
        val sql = "SELECT id, prompt, generated_code, created_at FROM saved_prompts ORDER BY id DESC"
        return try {
            connect().use { conn ->
                conn.createStatement().use { stmt ->
                    stmt.executeQuery(sql).use { rs ->
                        buildList {
                            while (rs.next()) {
                                add(
                                    SavedPrompt(
                                        id            = rs.getLong("id"),
                                        prompt        = rs.getString("prompt"),
                                        generatedCode = rs.getString("generated_code"),
                                        createdAt     = rs.getString("created_at"),
                                    )
                                )
                            }
                        }
                    }
                }
            }
        } catch (e: Exception) {
            log.error("Failed to read prompts", e)
            emptyList()
        }
    }

    /** Delete a single row by id. Returns true on success. */
    fun deleteById(id: Long): Boolean {
        return try {
            connect().use { conn ->
                conn.prepareStatement("DELETE FROM saved_prompts WHERE id = ?").use { ps ->
                    ps.setLong(1, id)
                    ps.executeUpdate() > 0
                }
            }
        } catch (e: Exception) {
            log.error("Failed to delete prompt id=$id", e)
            false
        }
    }
}