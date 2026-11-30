# Installation

## Server requirements

| Plugin | Version | Required |
|---|---|---|
| Paper | 26.3 | yes |
| Java | 25 | yes |
| FactionsUUID | 4.6.0 or newer 4.x (`dev.kitteh.factions`) | yes |
| FadedLab | 1.0.0 | when territories grant lab bonuses (see below) |
| Vault + an economy plugin | 1.7.x | for Downtown income and money rewards |
| PlaceholderAPI | 2.11+ | for placeholders |
| WorldGuard | 7.0.x | optional; plant footprints then also respect WorldGuard regions |
| FadedCore | not released | optional for now |

LuckPerms, DeluxeMenus, BattlePass, ShopGUIPlus, PlayerVaultsX and Citizens are **not integrated** in 0.1.0. Permissions work with any permissions plugin. A DeluxeMenus example menu that uses the placeholders is in `examples/deluxemenus-territories.yml`.

## Install

1. Stop the server.
2. Copy `FadedTerritories-0.1.0-SNAPSHOT.jar` into `plugins/`.
3. Start the server. The plugin creates `plugins/FadedTerritories/` with `config.yml`, `messages.yml`, `territories.yml` and `territories.db`.
4. If startup fails, the console lists every configuration problem and the plugin disables itself. Nothing is half-enabled.
5. Set up the districts in-game (see [TERRITORIES.md](TERRITORIES.md)). They ship disabled so the placeholder coordinates never protect real land.

### FadedLab requirement

When any enabled territory grants `DEALER_SELL`, `PROCESSING_SPEED` or `CROP_GROWTH`, and `integrations.fadedlab.required-for-lab-bonuses` is `true` (the default), FadedTerritories refuses to start without FadedLab. To run without FadedLab, set that key to `false`. Lab bonuses then have no effect.

### Storage

SQLite is the default and needs no setup. For MySQL or MariaDB:

```yaml
storage:
  type: MYSQL        # or MARIADB
  host: db.example
  port: 3306
  database: fadedrun
  username: fadedrun
  password: "..."
```

The JDBC drivers come from the Paper server jar (SQLite: `org.sqlite.JDBC`, MySQL/MariaDB: `com.mysql.cj.jdbc.Driver`). Tables are created and migrated automatically. Passwords are never logged.

## Building from source

Prerequisites: JDK 25, Maven 3.9+, internet access for Maven dependencies.

FadedLab is not published to a Maven repository, so install it into your local repository once:

```powershell
cd ..\FadedLab
mvn install -DskipTests
```

Then build FadedTerritories with Maven 3.9+:

```powershell
mvn clean verify
```

This compiles, runs all tests, fails on any error, and produces `target/FadedTerritories-0.1.0-SNAPSHOT.jar`.

CI: `.github/workflows/build.yml` checks out FadedLab next to this repository, installs it, and runs `mvn verify`. For a private FadedLab repository, set the `FADEDLAB_TOKEN` secret (and `FADEDLAB_REPOSITORY` if it moves). CI only uploads test reports, not the plugin JAR, so build the JAR yourself until releases are published.

## Dependencies bundled in the jar

Only HikariCP is bundled, relocated to `dev.aponder.fadedrun.territories.libs.hikari`. Paper, FactionsUUID, FadedLab, Vault, PlaceholderAPI, WorldGuard and the JDBC drivers are provided by the server and are **not** shaded.
