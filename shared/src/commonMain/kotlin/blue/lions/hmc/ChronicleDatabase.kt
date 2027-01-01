// SPDX-FileCopyrightText: 2026 HASEBA Junya (7pairs)
// SPDX-License-Identifier: Apache-2.0
// Source: https://github.com/7pairs/hmc

package blue.lions.hmc

import androidx.room.ColumnInfo
import androidx.room.ConstructedBy
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.RoomDatabase
import androidx.room.RoomDatabaseConstructor
import androidx.room.migration.Migration
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import kotlin.time.Clock
import kotlin.uuid.Uuid

internal const val CHRONICLE_FILENAME = "chronicle.db"
private const val NPM_RULE_ID = "npm-a1-v1"
private const val NPM_RULE_NAME = "日本プロ麻雀協会"
private const val MU_LEAGUE_RULE_ID = "mu-league-v1"
private const val MU_LEAGUE_RULE_NAME = "麻将連合"
private const val RMU_RULE_ID = "rmu-a1-v1"
private const val RMU_RULE_NAME = "RMU"

@Entity(tableName = "players", indices = [Index(value = ["name"], unique = true)])
internal data class PlayerEntity(@PrimaryKey val id: String, val name: String)

@Entity(tableName = "rules", indices = [Index(value = ["name"], unique = true)])
internal data class RuleEntity(
    @PrimaryKey val id: String,
    val name: String,
    val preset: Boolean,
)

@Entity(
    tableName = "rule_versions",
    foreignKeys = [ForeignKey(entity = RuleEntity::class, parentColumns = ["id"], childColumns = ["ruleId"])],
    indices = [Index(value = ["ruleId", "number"], unique = true)],
)
internal data class RuleVersionEntity(
    @PrimaryKey val id: String,
    val ruleId: String,
    val number: Int,
    val label: String?,
    val calculation: String,
    val first: Int,
    val second: Int,
    val third: Int,
    val fourth: Int,
)

internal data class RuleVersionRow(@Embedded val version: RuleVersionEntity, val name: String, val preset: Boolean)

@Entity(
    tableName = "leagues",
    foreignKeys = [
        ForeignKey(entity = RuleEntity::class, parentColumns = ["id"], childColumns = ["ruleId"]),
        ForeignKey(entity = RuleVersionEntity::class, parentColumns = ["id"], childColumns = ["pinnedVersionId"]),
    ],
    indices = [Index("ruleId"), Index("pinnedVersionId")],
)
internal data class LeagueEntity(@PrimaryKey val id: String, val name: String, val ruleId: String, val pinnedVersionId: String?)

@Entity(
    tableName = "league_members",
    primaryKeys = ["leagueId", "playerId"],
    foreignKeys = [
        ForeignKey(entity = LeagueEntity::class, parentColumns = ["id"], childColumns = ["leagueId"]),
        ForeignKey(entity = PlayerEntity::class, parentColumns = ["id"], childColumns = ["playerId"]),
    ],
    indices = [Index("playerId")],
)
internal data class LeagueMemberEntity(val leagueId: String, val playerId: String)

@Entity(
    tableName = "matches",
    foreignKeys = [
        ForeignKey(entity = LeagueEntity::class, parentColumns = ["id"], childColumns = ["leagueId"]),
        ForeignKey(entity = RuleVersionEntity::class, parentColumns = ["id"], childColumns = ["ruleId"]),
    ],
    indices = [Index("leagueId"), Index("ruleId")],
)
internal data class MatchEntity(
    @PrimaryKey val id: String,
    val savedAtMillis: Long,
    val leagueId: String,
    val ruleId: String,
    @ColumnInfo(defaultValue = "0") val playedAtMillis: Long = savedAtMillis,
)

@Entity(tableName = "deleted_matches")
internal data class DeletedMatchEntity(@PrimaryKey val id: String)

@Entity(
    tableName = "match_seats",
    primaryKeys = ["matchId", "seat"],
    foreignKeys = [
        ForeignKey(entity = MatchEntity::class, parentColumns = ["id"], childColumns = ["matchId"]),
        ForeignKey(entity = PlayerEntity::class, parentColumns = ["id"], childColumns = ["playerId"]),
    ],
    indices = [Index("playerId"), Index(value = ["matchId", "playerId"], unique = true)],
)
internal data class SeatEntity(
    val matchId: String,
    val seat: String,
    val playerId: String,
    val score: Int,
    val penaltyInTenths: Int? = null,
)

internal data class MatchHistoryRow(
    val matchId: String,
    val leagueId: String,
    val savedAtMillis: Long,
    val playedAtMillis: Long,
    @Embedded val rule: RuleVersionRow,
    val seat: String,
    val playerId: String,
    val playerName: String,
    val score: Int,
    val penaltyInTenths: Int?,
)

@Dao
internal interface ChronicleDao {
    @Query(
        """
        SELECT leagues.id, leagues.name,
            (SELECT count(*) FROM league_members WHERE leagueId = leagues.id) AS memberCount,
            (SELECT count(*) FROM matches WHERE leagueId = leagues.id) AS matchCount
        FROM leagues ORDER BY leagues.rowid
        """,
    )
    suspend fun leagues(): List<LeagueSummary>

    @Query("SELECT id FROM leagues WHERE name = :name AND id != :id LIMIT 1")
    suspend fun otherLeagueWithName(id: String, name: String): String?

    @Insert
    suspend fun insertLeague(league: LeagueEntity)

    @Query("UPDATE leagues SET name = :name WHERE id = :id")
    suspend fun renameLeague(id: String, name: String): Int

    @Query("UPDATE leagues SET ruleId = :ruleId, pinnedVersionId = :pinnedVersionId WHERE id = :leagueId")
    suspend fun updateLeagueRule(leagueId: String, ruleId: String, pinnedVersionId: String?): Int

    @Query("SELECT name FROM leagues WHERE ruleId = :ruleId ORDER BY rowid")
    suspend fun leaguesUsingRule(ruleId: String): List<String>

    @Query("""
        SELECT versions.*, rules.name, rules.preset FROM rule_versions versions
        JOIN rules ON rules.id = versions.ruleId
        ORDER BY CASE WHEN rules.preset = 1 THEN
            CASE rules.id WHEN '$INITIAL_RULE_ID' THEN 0 WHEN '$NPM_RULE_ID' THEN 1 WHEN '$SAIKOUISEN_RULE_ID' THEN 2
                WHEN '$MU_LEAGUE_RULE_ID' THEN 3 WHEN '$RMU_RULE_ID' THEN 4 WHEN '$WRC_RULE_ID' THEN 5 ELSE 6 END
            ELSE 7 END, rules.rowid, versions.number
    """)
    suspend fun rules(): List<RuleVersionRow>

    @Query("SELECT versions.*, rules.name, rules.preset FROM rule_versions versions JOIN rules ON rules.id = versions.ruleId WHERE versions.id = :id")
    suspend fun ruleVersion(id: String): RuleVersionRow?

    @Query("SELECT versions.*, rules.name, rules.preset FROM rule_versions versions JOIN rules ON rules.id = versions.ruleId WHERE rules.id = :ruleId ORDER BY versions.number DESC LIMIT 1")
    suspend fun latestRuleVersion(ruleId: String): RuleVersionRow?

    @Query("SELECT id FROM rules WHERE name = :name")
    suspend fun ruleIdByName(name: String): String?

    @Insert
    suspend fun insertRule(rule: RuleEntity)

    @Insert
    suspend fun insertRuleVersion(version: RuleVersionEntity)

    @Query("UPDATE rules SET name = :name WHERE id = :id")
    suspend fun renameRule(id: String, name: String): Int

    @Query("SELECT * FROM players ORDER BY rowid")
    suspend fun players(): List<PlayerEntity>

    @Query(
        """
        SELECT players.* FROM players
        JOIN league_members ON league_members.playerId = players.id
        WHERE league_members.leagueId = :leagueId
        ORDER BY players.rowid
        """,
    )
    suspend fun leaguePlayers(leagueId: String): List<PlayerEntity>

    @Query("SELECT id FROM players WHERE name = :name")
    suspend fun playerIdByName(name: String): String?

    @Insert
    suspend fun insertPlayer(player: PlayerEntity)

    @Insert
    suspend fun insertMember(member: LeagueMemberEntity)

    @Query("UPDATE players SET name = :name WHERE id = :id")
    suspend fun rename(id: String, name: String): Int

    @Query(
        """
        SELECT versions.*, rules.name, rules.preset FROM leagues
        JOIN rules ON rules.id = leagues.ruleId
        JOIN rule_versions versions ON versions.ruleId = rules.id
        WHERE leagues.id = :leagueId AND (leagues.pinnedVersionId IS NULL OR versions.id = leagues.pinnedVersionId)
        ORDER BY versions.number DESC LIMIT 1
        """,
    )
    suspend fun currentRule(leagueId: String): RuleVersionRow

    @Query(
        """
        SELECT matches.id AS matchId, matches.leagueId, matches.savedAtMillis, matches.playedAtMillis,
               versions.*, rules.name, rules.preset,
               match_seats.seat, match_seats.playerId, players.name AS playerName, match_seats.score,
               match_seats.penaltyInTenths
        FROM matches
        JOIN rule_versions versions ON versions.id = matches.ruleId
        JOIN rules ON rules.id = versions.ruleId
        JOIN match_seats ON match_seats.matchId = matches.id
        JOIN players ON players.id = match_seats.playerId
        WHERE matches.leagueId = :leagueId
        """,
    )
    suspend fun history(leagueId: String): List<MatchHistoryRow>

    @Query("SELECT playerId FROM league_members WHERE leagueId = :leagueId AND playerId IN (:ids)")
    suspend fun members(leagueId: String, ids: List<String>): List<String>

    @Query("SELECT * FROM matches WHERE id = :id")
    suspend fun match(id: String): MatchEntity?

    @Query("SELECT EXISTS(SELECT 1 FROM deleted_matches WHERE id = :id)")
    suspend fun isMatchDeleted(id: String): Boolean

    @Insert
    suspend fun insertDeletedMatch(match: DeletedMatchEntity)

    @Query("UPDATE matches SET ruleId = :ruleId, playedAtMillis = :playedAtMillis WHERE id = :id")
    suspend fun updateMatchRuleAndPlayedAt(id: String, ruleId: String, playedAtMillis: Long)

    @Query("SELECT * FROM match_seats WHERE matchId = :id")
    suspend fun seats(id: String): List<SeatEntity>

    @Query("DELETE FROM match_seats WHERE matchId = :id")
    suspend fun deleteSeats(id: String)

    @Query("DELETE FROM matches WHERE id = :id AND leagueId = :leagueId")
    suspend fun deleteMatch(id: String, leagueId: String)

    @Insert
    suspend fun insertMatch(match: MatchEntity)

    @Insert
    suspend fun insertSeats(seats: List<SeatEntity>)
}

@Database(
    entities = [
        PlayerEntity::class, RuleEntity::class, RuleVersionEntity::class, LeagueEntity::class,
        LeagueMemberEntity::class, MatchEntity::class, SeatEntity::class, DeletedMatchEntity::class,
    ],
    version = 11,
)
@ConstructedBy(ChronicleDatabaseConstructor::class)
internal abstract class ChronicleDatabase : RoomDatabase() {
    abstract fun chronicle(): ChronicleDao
}

@Suppress("NO_ACTUAL_FOR_EXPECT")
internal expect object ChronicleDatabaseConstructor : RoomDatabaseConstructor<ChronicleDatabase> {
    override fun initialize(): ChronicleDatabase
}

private val addPlayedAt = object : Migration(1, 2) {
    override fun migrate(connection: SQLiteConnection) {
        connection.execSQL("ALTER TABLE matches ADD COLUMN playedAtMillis INTEGER NOT NULL DEFAULT 0")
        connection.execSQL("UPDATE matches SET playedAtMillis = savedAtMillis")
    }
}

private val addSaikouisenRule = object : Migration(2, 3) {
    override fun migrate(connection: SQLiteConnection) {
        connection.execSQL(
            "INSERT INTO rules (id, name, calculation, first, second, third, fourth) " +
                "VALUES ('$SAIKOUISEN_RULE_ID', '最高位戦', '$SAIKOUISEN_CALCULATION', 30, 10, -10, -30)",
        )
    }
}

private val addDeletedMatches = object : Migration(3, 4) {
    override fun migrate(connection: SQLiteConnection) {
        connection.execSQL("CREATE TABLE deleted_matches (id TEXT NOT NULL PRIMARY KEY)")
    }
}

private val addRuleVersions = object : Migration(4, 5) {
    override fun migrate(connection: SQLiteConnection) = with(connection) {
        execSQL("CREATE TABLE new_rules (id TEXT NOT NULL PRIMARY KEY, name TEXT NOT NULL, preset INTEGER NOT NULL)")
        execSQL(
            """
            CREATE TABLE rule_versions (
                id TEXT NOT NULL PRIMARY KEY, ruleId TEXT NOT NULL, number INTEGER NOT NULL, label TEXT,
                calculation TEXT NOT NULL, first INTEGER NOT NULL, second INTEGER NOT NULL,
                third INTEGER NOT NULL, fourth INTEGER NOT NULL,
                FOREIGN KEY (ruleId) REFERENCES new_rules(id)
            )
            """,
        )
        execSQL(
            """
            CREATE TABLE new_leagues (
                id TEXT NOT NULL PRIMARY KEY, name TEXT NOT NULL, ruleId TEXT NOT NULL, pinnedVersionId TEXT,
                FOREIGN KEY (ruleId) REFERENCES new_rules(id),
                FOREIGN KEY (pinnedVersionId) REFERENCES rule_versions(id)
            )
            """,
        )
        execSQL(
            """
            CREATE TABLE new_league_members (
                leagueId TEXT NOT NULL, playerId TEXT NOT NULL, PRIMARY KEY (leagueId, playerId),
                FOREIGN KEY (leagueId) REFERENCES new_leagues(id), FOREIGN KEY (playerId) REFERENCES players(id)
            )
            """,
        )
        execSQL(
            """
            CREATE TABLE new_matches (
                id TEXT NOT NULL PRIMARY KEY, savedAtMillis INTEGER NOT NULL, leagueId TEXT NOT NULL,
                ruleId TEXT NOT NULL, playedAtMillis INTEGER NOT NULL DEFAULT 0,
                FOREIGN KEY (leagueId) REFERENCES new_leagues(id), FOREIGN KEY (ruleId) REFERENCES rule_versions(id)
            )
            """,
        )
        execSQL(
            """
            CREATE TABLE new_match_seats (
                matchId TEXT NOT NULL, seat TEXT NOT NULL, playerId TEXT NOT NULL, score INTEGER NOT NULL,
                PRIMARY KEY (matchId, seat), FOREIGN KEY (matchId) REFERENCES new_matches(id),
                FOREIGN KEY (playerId) REFERENCES players(id)
            )
            """,
        )
        execSQL(
            "INSERT INTO new_rules SELECT id, name, id IN ('$INITIAL_RULE_ID', '$SAIKOUISEN_RULE_ID') FROM rules ORDER BY rowid",
        )
        execSQL("INSERT INTO rule_versions SELECT id, id, 1, NULL, calculation, first, second, third, fourth FROM rules")
        execSQL(
            """
            INSERT INTO new_leagues SELECT leagues.id, leagues.name, leagues.ruleId,
                CASE WHEN new_rules.preset = 1 THEN leagues.ruleId END
            FROM leagues JOIN new_rules ON new_rules.id = leagues.ruleId ORDER BY leagues.rowid
            """,
        )
        execSQL("INSERT INTO new_league_members SELECT leagueId, playerId FROM league_members")
        execSQL("INSERT INTO new_matches SELECT id, savedAtMillis, leagueId, ruleId, playedAtMillis FROM matches")
        execSQL("INSERT INTO new_match_seats SELECT matchId, seat, playerId, score FROM match_seats")

        val tables = listOf("rules", "leagues", "league_members", "matches", "match_seats")
        tables.asReversed().forEach { execSQL("DROP TABLE $it") }
        tables.forEach { execSQL("ALTER TABLE new_$it RENAME TO $it") }
        execSQL("CREATE UNIQUE INDEX index_rules_name ON rules(name)")
        execSQL("CREATE UNIQUE INDEX index_rule_versions_ruleId_number ON rule_versions(ruleId, number)")
        execSQL("CREATE INDEX index_leagues_ruleId ON leagues(ruleId)")
        execSQL("CREATE INDEX index_leagues_pinnedVersionId ON leagues(pinnedVersionId)")
        execSQL("CREATE INDEX index_league_members_playerId ON league_members(playerId)")
        execSQL("CREATE INDEX index_matches_leagueId ON matches(leagueId)")
        execSQL("CREATE INDEX index_matches_ruleId ON matches(ruleId)")
        execSQL("CREATE INDEX index_match_seats_playerId ON match_seats(playerId)")
        execSQL("CREATE UNIQUE INDEX index_match_seats_matchId_playerId ON match_seats(matchId, playerId)")
    }
}

private fun SQLiteConnection.insertWrcPreset() {
    execSQL("INSERT INTO rules (id, name, preset) VALUES ('$WRC_RULE_ID', '$WRC_RULE_NAME', 1)")
    execSQL(
        "INSERT INTO rule_versions (id, ruleId, number, label, calculation, first, second, third, fourth) " +
            "VALUES ('$WRC_RULE_ID', '$WRC_RULE_ID', 1, '2025', '$WRC_CALCULATION', 15, 5, -5, -15)",
    )
}

private fun SQLiteConnection.reservePresetName(presetName: String) {
    val hasCollision = prepare("SELECT 1 FROM rules WHERE name = ? AND preset = 0").use { statement ->
        statement.bindText(1, presetName)
        statement.step()
    }
    if (!hasCollision) return

    var userName = "${presetName}（ユーザー）"
    prepare("SELECT 1 FROM rules WHERE name = ?").use { statement ->
        var number = 2
        statement.bindText(1, userName)
        while (statement.step()) {
            userName = "${presetName}（ユーザー${number++}）"
            statement.reset()
            statement.bindText(1, userName)
        }
    }
    prepare("UPDATE rules SET name = ? WHERE name = ?").use { statement ->
        statement.bindText(1, userName)
        statement.bindText(2, presetName)
        statement.step()
    }
}

private val addWrcPreset = object : Migration(5, 6) {
    override fun migrate(connection: SQLiteConnection) {
        connection.reservePresetName(WRC_RULE_NAME)
        connection.insertWrcPreset()
    }
}

private fun SQLiteConnection.insertMLeagueV2() {
    execSQL(
        "INSERT INTO rule_versions (id, ruleId, number, calculation, first, second, third, fourth) " +
            "VALUES ('$M_LEAGUE_V2_ID', '$INITIAL_RULE_ID', 2, '$M_LEAGUE_V2_CALCULATION', 50, 10, -10, -30)",
    )
}

private val addMLeagueV2 = object : Migration(6, 7) {
    override fun migrate(connection: SQLiteConnection) {
        connection.insertMLeagueV2()
    }
}

private fun SQLiteConnection.insertMuLeaguePreset() {
    execSQL("INSERT INTO rules (id, name, preset) VALUES ('$MU_LEAGUE_RULE_ID', '$MU_LEAGUE_RULE_NAME', 1)")
    execSQL(
        "INSERT INTO rule_versions (id, ruleId, number, label, calculation, first, second, third, fourth) " +
            "VALUES ('$MU_LEAGUE_RULE_ID', '$MU_LEAGUE_RULE_ID', 1, '第24期μリーグ', '$WRC_CALCULATION', 12, 4, -4, -12)",
    )
}

private val addMuLeaguePreset = object : Migration(7, 8) {
    override fun migrate(connection: SQLiteConnection) {
        connection.reservePresetName(MU_LEAGUE_RULE_NAME)
        connection.insertMuLeaguePreset()
    }
}

private fun SQLiteConnection.insertRmuPreset() {
    execSQL("INSERT INTO rules (id, name, preset) VALUES ('$RMU_RULE_ID', '$RMU_RULE_NAME', 1)")
    execSQL(
        "INSERT INTO rule_versions (id, ruleId, number, label, calculation, first, second, third, fourth) " +
            "VALUES ('$RMU_RULE_ID', '$RMU_RULE_ID', 1, '第18期令昭位戦A1リーグ', '$WRC_CALCULATION', 15, 5, -5, -15)",
    )
}

private val addRmuPreset = object : Migration(8, 9) {
    override fun migrate(connection: SQLiteConnection) {
        connection.reservePresetName(RMU_RULE_NAME)
        connection.insertRmuPreset()
    }
}

private fun SQLiteConnection.insertNpmPreset() {
    execSQL("INSERT INTO rules (id, name, preset) VALUES ('$NPM_RULE_ID', '$NPM_RULE_NAME', 1)")
    execSQL(
        "INSERT INTO rule_versions (id, ruleId, number, label, calculation, first, second, third, fourth) " +
            "VALUES ('$NPM_RULE_ID', '$NPM_RULE_ID', 1, '第25期雀王戦A1リーグ', '$NPM_CALCULATION', 50, 10, -10, -30)",
    )
}

private val addNpmPreset = object : Migration(9, 10) {
    override fun migrate(connection: SQLiteConnection) {
        connection.reservePresetName(NPM_RULE_NAME)
        connection.insertNpmPreset()
    }
}

private val addMatchPenalties = object : Migration(10, 11) {
    override fun migrate(connection: SQLiteConnection) {
        connection.execSQL("ALTER TABLE match_seats ADD COLUMN penaltyInTenths INTEGER")
    }
}

internal fun openChronicle(builder: RoomDatabase.Builder<ChronicleDatabase>): ChronicleDatabase =
    builder
        .setDriver(BundledSQLiteDriver())
        .addMigrations(
            addPlayedAt, addSaikouisenRule, addDeletedMatches, addRuleVersions,
            addWrcPreset, addMLeagueV2, addMuLeaguePreset, addRmuPreset, addNpmPreset, addMatchPenalties,
        )
        .addCallback(object : RoomDatabase.Callback() {
            override fun onCreate(connection: SQLiteConnection) {
                connection.execSQL(
                    "INSERT INTO rules (id, name, preset) VALUES " +
                        "('$INITIAL_RULE_ID', 'Mリーグ', 1), ('$SAIKOUISEN_RULE_ID', '最高位戦', 1)",
                )
                connection.execSQL(
                    "INSERT INTO rule_versions (id, ruleId, number, calculation, first, second, third, fourth) VALUES " +
                        "('$INITIAL_RULE_ID', '$INITIAL_RULE_ID', 1, '$M_LEAGUE_CALCULATION', 50, 10, -10, -30), " +
                        "('$SAIKOUISEN_RULE_ID', '$SAIKOUISEN_RULE_ID', 1, '$SAIKOUISEN_CALCULATION', 30, 10, -10, -30)",
                )
                connection.insertMLeagueV2()
                connection.insertWrcPreset()
                connection.insertMuLeaguePreset()
                connection.insertRmuPreset()
                connection.insertNpmPreset()
                connection.execSQL(
                    "INSERT INTO leagues (id, name, ruleId, pinnedVersionId) " +
                        "VALUES ('$INITIAL_LEAGUE_ID', '初期リーグ', '$INITIAL_RULE_ID', '$M_LEAGUE_V2_ID')",
                )
            }
        })
        .build()

class AppContainer internal constructor(
    database: ChronicleDatabase,
    private val historyDisplayStorage: HistoryDisplayStorage,
    private val csvOrderStorage: CsvOrderStorage,
) {
    internal val repository: ChronicleRepository = RoomChronicleRepository(database)

    fun createState(): ChronicleState = createState(draft = null)

    internal fun createState(draft: ChronicleTaskDraft?): ChronicleState =
        ChronicleState(
            repository, { Uuid.random().toString() }, { Clock.System.now().toEpochMilliseconds() }, draft,
            historyDisplayStorage = historyDisplayStorage, csvOrderStorage = csvOrderStorage,
        )
}
