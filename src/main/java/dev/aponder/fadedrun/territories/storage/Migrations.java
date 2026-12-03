/*
 * FadedTerritories - Copyright (c) Anthony Ponder / APonder.dev
 */
package dev.aponder.fadedrun.territories.storage;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.function.Function;
import java.util.logging.Logger;

/**
 * Versioned schema migrations. Each migration runs once, in its own transaction, and records its
 * version in {@code <prefix>schema_version}. Never edit a released migration: add a new one.
 */
public final class Migrations {

    /** One schema step. {@code statements} receives the store, for table names and dialect. */
    public record Migration(int version, String description, Function<DataStore, List<String>> statements) {
    }

    /** All migrations, oldest first. */
    public static final List<Migration> ALL = List.of(
            new Migration(1, "initial schema", Migrations::v1),
            new Migration(2, "sale and processing statistics", Migrations::v2),
            new Migration(3, "bounties and daily streaks", Migrations::v3),
            new Migration(4, "family wars", Migrations::v4),
            new Migration(5, "shop stall rentals", Migrations::v5),
            new Migration(6, "stash hunt", Migrations::v6),
            new Migration(7, "street rep", Migrations::v7),
            new Migration(8, "contracts, milestones, faction boosts, featured stalls", Migrations::v8),
            new Migration(9, "alt watch, referrals, faction alembic, money snapshots", Migrations::v9),
            new Migration(10, "season recap", Migrations::v10),
            new Migration(11, "duel ratings, reports", Migrations::v11));

    private Migrations() {
    }

    private static List<String> v1(DataStore db) {
        Dialect d = db.dialect();
        return List.of(
                "CREATE TABLE IF NOT EXISTS " + db.table("territory_state") + " ("
                        + "territory_id VARCHAR(64) NOT NULL PRIMARY KEY,"
                        + "state VARCHAR(16) NOT NULL,"
                        + "owner_faction VARCHAR(64) NULL,"
                        + "owner_since BIGINT NOT NULL DEFAULT 0,"
                        + "owned_until BIGINT NOT NULL DEFAULT 0,"
                        + "cooldown_until BIGINT NOT NULL DEFAULT 0,"
                        + "capturing_faction VARCHAR(64) NULL,"
                        + "progress DOUBLE NOT NULL DEFAULT 0,"
                        + "ownership_id VARCHAR(36) NULL,"
                        + "updated_at BIGINT NOT NULL)",
                "CREATE TABLE IF NOT EXISTS " + db.table("faction_progress") + " ("
                        + "faction_id VARCHAR(64) NOT NULL PRIMARY KEY,"
                        + "xp BIGINT NOT NULL DEFAULT 0,"
                        + "reputation BIGINT NOT NULL DEFAULT 0,"
                        + "captures INT NOT NULL DEFAULT 0,"
                        + "defenses INT NOT NULL DEFAULT 0,"
                        + "raid_victories INT NOT NULL DEFAULT 0,"
                        + "control_seconds BIGINT NOT NULL DEFAULT 0,"
                        + "harvests BIGINT NOT NULL DEFAULT 0,"
                        + "income_earned DOUBLE NOT NULL DEFAULT 0,"
                        + "updated_at BIGINT NOT NULL)",
                "CREATE TABLE IF NOT EXISTS " + db.table("income_payouts") + " ("
                        + "payout_key VARCHAR(160) NOT NULL PRIMARY KEY,"
                        + "territory_id VARCHAR(64) NOT NULL,"
                        + "ownership_id VARCHAR(36) NOT NULL,"
                        + "period_index INT NOT NULL,"
                        + "faction_id VARCHAR(64) NOT NULL,"
                        + "amount DOUBLE NOT NULL,"
                        + "status VARCHAR(16) NOT NULL,"
                        + "detail VARCHAR(255) NULL,"
                        + "created_at BIGINT NOT NULL,"
                        + "updated_at BIGINT NOT NULL)",
                "CREATE TABLE IF NOT EXISTS " + db.table("raid_victories") + " ("
                        + "attacker VARCHAR(64) NOT NULL,"
                        + "defender VARCHAR(64) NOT NULL,"
                        + "occurred_at BIGINT NOT NULL,"
                        + "PRIMARY KEY (attacker, defender, occurred_at))",
                "CREATE TABLE IF NOT EXISTS " + db.table("audit_log") + " ("
                        + "id " + d.autoIncrementPrimaryKey() + ","
                        + "occurred_at BIGINT NOT NULL,"
                        + "actor VARCHAR(64) NOT NULL,"
                        + "action VARCHAR(64) NOT NULL,"
                        + "target VARCHAR(128) NULL,"
                        + "details VARCHAR(1024) NULL)",
                "CREATE TABLE IF NOT EXISTS " + db.table("capture_history") + " ("
                        + "id " + d.autoIncrementPrimaryKey() + ","
                        + "territory_id VARCHAR(64) NOT NULL,"
                        + "faction_id VARCHAR(64) NULL,"
                        + "event VARCHAR(32) NOT NULL,"
                        + "occurred_at BIGINT NOT NULL)");
    }

    private static List<String> v8(DataStore db) {
        return List.of(
                "CREATE TABLE IF NOT EXISTS " + db.table("contract_progress") + " ("
                        + "player VARCHAR(36) NOT NULL,"
                        + "week BIGINT NOT NULL,"
                        + "contract VARCHAR(64) NOT NULL,"
                        + "progress DOUBLE NOT NULL,"
                        + "done INT NOT NULL,"
                        + "PRIMARY KEY (player, week, contract))",
                "CREATE TABLE IF NOT EXISTS " + db.table("milestones_done") + " ("
                        + "player VARCHAR(36) NOT NULL,"
                        + "milestone VARCHAR(64) NOT NULL,"
                        + "done_at BIGINT NOT NULL,"
                        + "PRIMARY KEY (player, milestone))",
                "CREATE TABLE IF NOT EXISTS " + db.table("faction_boosts") + " ("
                        + "faction VARCHAR(64) NOT NULL,"
                        + "kind VARCHAR(16) NOT NULL,"
                        + "expires_at BIGINT NOT NULL,"
                        + "PRIMARY KEY (faction, kind))",
                "CREATE TABLE IF NOT EXISTS " + db.table("stall_features") + " ("
                        + "region VARCHAR(64) NOT NULL PRIMARY KEY,"
                        + "until BIGINT NOT NULL)");
    }

    private static List<String> v7(DataStore db) {
        return List.of("CREATE TABLE IF NOT EXISTS " + db.table("street_rep") + " ("
                + "player VARCHAR(36) NOT NULL PRIMARY KEY,"
                + "rep DOUBLE NOT NULL,"
                + "best_tier INT NOT NULL,"
                + "week BIGINT NOT NULL)");
    }

    private static List<String> v6(DataStore db) {
        return List.of("CREATE TABLE IF NOT EXISTS " + db.table("stash_finds") + " ("
                + "player VARCHAR(36) NOT NULL,"
                + "stash VARCHAR(64) NOT NULL,"
                + "found_at BIGINT NOT NULL,"
                + "PRIMARY KEY (player, stash))");
    }

    private static List<String> v5(DataStore db) {
        return List.of(
                "CREATE TABLE IF NOT EXISTS " + db.table("stalls") + " ("
                        + "region VARCHAR(64) NOT NULL PRIMARY KEY,"
                        + "renter VARCHAR(36) NOT NULL,"
                        + "paid_until BIGINT NOT NULL)",
                "CREATE TABLE IF NOT EXISTS " + db.table("stall_returns") + " ("
                        + "player VARCHAR(36) NOT NULL,"
                        + "created_at BIGINT NOT NULL,"
                        + "data TEXT NOT NULL,"
                        + "PRIMARY KEY (player, created_at))");
    }

    private static List<String> v11(DataStore db) {
        Dialect d = db.dialect();
        return List.of(
                "CREATE TABLE IF NOT EXISTS " + db.table("duel_ratings") + " ("
                        + "player VARCHAR(36) NOT NULL PRIMARY KEY,"
                        + "rating INT NOT NULL,"
                        + "wins INT NOT NULL,"
                        + "losses INT NOT NULL,"
                        + "updated_at BIGINT NOT NULL)",
                "CREATE TABLE IF NOT EXISTS " + db.table("reports") + " ("
                        + "id " + d.autoIncrementPrimaryKey() + ","
                        + "type VARCHAR(16) NOT NULL,"
                        + "reporter VARCHAR(36) NOT NULL,"
                        + "target VARCHAR(36),"
                        + "reason VARCHAR(512) NOT NULL,"
                        + "created_at BIGINT NOT NULL,"
                        + "status VARCHAR(16) NOT NULL,"
                        + "staff VARCHAR(36),"
                        + "note VARCHAR(512),"
                        + "closed_at BIGINT NOT NULL DEFAULT 0,"
                        + "notified INT NOT NULL DEFAULT 0,"
                        + "world VARCHAR(64),"
                        + "x DOUBLE NOT NULL DEFAULT 0,"
                        + "y DOUBLE NOT NULL DEFAULT 0,"
                        + "z DOUBLE NOT NULL DEFAULT 0)",
                "CREATE INDEX " + db.table("reports_status") + " ON " + db.table("reports") + " (status)");
    }

    private static List<String> v10(DataStore db) {
        return List.of(
                "CREATE TABLE IF NOT EXISTS " + db.table("season_stats") + " ("
                        + "player VARCHAR(36) NOT NULL,"
                        + "stat VARCHAR(32) NOT NULL,"
                        + "amount DOUBLE NOT NULL,"
                        + "PRIMARY KEY (player, stat))",
                "CREATE TABLE IF NOT EXISTS " + db.table("season_recaps") + " ("
                        + "season VARCHAR(64) NOT NULL,"
                        + "player VARCHAR(36) NOT NULL,"
                        + "stat VARCHAR(32) NOT NULL,"
                        + "amount DOUBLE NOT NULL,"
                        + "ended_at BIGINT NOT NULL,"
                        + "PRIMARY KEY (season, player, stat))");
    }

    private static List<String> v9(DataStore db) {
        return List.of(
                "CREATE TABLE IF NOT EXISTS " + db.table("player_addresses") + " ("
                        + "player VARCHAR(36) NOT NULL,"
                        + "address_hash VARCHAR(64) NOT NULL,"
                        + "last_seen BIGINT NOT NULL,"
                        + "PRIMARY KEY (player, address_hash))",
                "CREATE INDEX " + db.table("player_addresses_hash") + " ON " + db.table("player_addresses") + " (address_hash)",
                "CREATE TABLE IF NOT EXISTS " + db.table("referrals") + " ("
                        + "referred VARCHAR(36) NOT NULL PRIMARY KEY,"
                        + "referrer VARCHAR(36) NOT NULL,"
                        + "created_at BIGINT NOT NULL,"
                        + "new_rewarded INT NOT NULL DEFAULT 0,"
                        + "referrer_rewarded INT NOT NULL DEFAULT 0)",
                "CREATE TABLE IF NOT EXISTS " + db.table("faction_alembic") + " ("
                        + "faction VARCHAR(64) NOT NULL PRIMARY KEY,"
                        + "level INT NOT NULL,"
                        + "updated_at BIGINT NOT NULL)",
                "CREATE TABLE IF NOT EXISTS " + db.table("economy_snapshots") + " ("
                        + "day BIGINT NOT NULL PRIMARY KEY,"
                        + "total DOUBLE NOT NULL,"
                        + "accounts INT NOT NULL,"
                        + "top10_share DOUBLE NOT NULL,"
                        + "created_at BIGINT NOT NULL)");
    }

    private static List<String> v4(DataStore db) {
        return List.of(
                "CREATE TABLE IF NOT EXISTS " + db.table("family_members") + " ("
                        + "player VARCHAR(36) NOT NULL PRIMARY KEY,"
                        + "family VARCHAR(32) NOT NULL,"
                        + "joined_at BIGINT NOT NULL,"
                        + "week_points DOUBLE NOT NULL,"
                        + "season_points DOUBLE NOT NULL,"
                        + "pending VARCHAR(16))",
                "CREATE TABLE IF NOT EXISTS " + db.table("family_points") + " ("
                        + "family VARCHAR(32) NOT NULL,"
                        + "week BIGINT NOT NULL,"
                        + "points DOUBLE NOT NULL,"
                        + "PRIMARY KEY (family, week))",
                "CREATE TABLE IF NOT EXISTS " + db.table("family_meta") + " ("
                        + "meta_key VARCHAR(32) NOT NULL PRIMARY KEY,"
                        + "meta_value VARCHAR(255) NOT NULL)");
    }

    private static List<String> v3(DataStore db) {
        return List.of(
                "CREATE TABLE IF NOT EXISTS " + db.table("bounties") + " ("
                        + "target VARCHAR(36) NOT NULL PRIMARY KEY,"
                        + "amount DOUBLE NOT NULL,"
                        + "updated_at BIGINT NOT NULL)",
                "CREATE TABLE IF NOT EXISTS " + db.table("daily_streaks") + " ("
                        + "player VARCHAR(36) NOT NULL PRIMARY KEY,"
                        + "last_day BIGINT NOT NULL,"
                        + "streak INT NOT NULL)");
    }

    private static List<String> v2(DataStore db) {
        String t = db.table("faction_progress");
        return List.of(
                "ALTER TABLE " + t + " ADD COLUMN items_sold BIGINT NOT NULL DEFAULT 0",
                "ALTER TABLE " + t + " ADD COLUMN sales_value DOUBLE NOT NULL DEFAULT 0",
                "ALTER TABLE " + t + " ADD COLUMN jobs_processed BIGINT NOT NULL DEFAULT 0");
    }

    /**
     * Applies every pending migration. Runs on the database pool.
     *
     * @return the schema version after migrating
     */
    public static int migrate(Connection connection, DataStore db, Logger logger) throws SQLException {
        String versionTable = db.table("schema_version");
        try (Statement s = connection.createStatement()) {
            s.execute("CREATE TABLE IF NOT EXISTS " + versionTable + " (version INT NOT NULL PRIMARY KEY, applied_at BIGINT NOT NULL)");
        }
        int current = 0;
        try (Statement s = connection.createStatement();
             ResultSet rs = s.executeQuery("SELECT MAX(version) FROM " + versionTable)) {
            if (rs.next()) {
                current = rs.getInt(1);
            }
        }
        int latest = ALL.getLast().version();
        if (current > latest) {
            throw new SQLException("Database schema version " + current + " is newer than this plugin supports (" + latest
                    + "). Refusing to start to avoid damaging data.");
        }
        boolean previous = connection.getAutoCommit();
        for (Migration migration : ALL) {
            if (migration.version() <= current) {
                continue;
            }
            connection.setAutoCommit(false);
            try (Statement s = connection.createStatement()) {
                for (String sql : migration.statements().apply(db)) {
                    s.execute(sql);
                }
                try (PreparedStatement ps = connection.prepareStatement(
                        "INSERT INTO " + versionTable + " (version, applied_at) VALUES (?, ?)")) {
                    ps.setInt(1, migration.version());
                    ps.setLong(2, System.currentTimeMillis());
                    ps.executeUpdate();
                }
                connection.commit();
                current = migration.version();
                logger.info("Applied database migration " + migration.version() + ": " + migration.description());
            } catch (SQLException e) {
                connection.rollback();
                throw e;
            } finally {
                connection.setAutoCommit(previous);
            }
        }
        return current;
    }
}
