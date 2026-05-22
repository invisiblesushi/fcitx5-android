# Offline CE dictionary (SQLite)

The app reads `cedict.sqlite` from this folder at runtime (`assets/cedict/cedict.sqlite`).

## Source

Prebuilt `cedict.sqlite` comes from [CC-CEDICT-Chinese-Dictionary-English-Glossary-Frequency-Sorter](https://github.com/invisiblesushi/CC-CEDICT-Chinese-Dictionary-English-Glossary-Frequency-Sorter): run the .NET tool, then use `data/output/dictionary.db` (see that repo’s README). The binary is not committed here (see root `.gitignore`).

## Add or update the database

Copy your prebuilt `dictionary.db` here as **`cedict.sqlite`**, or run from the repo root:

```powershell
.\gradlew.bat :app:syncPrebuiltCeDict
```

Default source path (override with `-PcedictDbSource=...` or env `CEDICT_DB_SOURCE`):

`Chinese Dictionary English glossary frequency sorter\data\output\dictionary.db`

## Schema expected by the app

Table **`entries`**:

| Column | Description |
|--------|-------------|
| `simplified` | Simplified Chinese (lookup key) |
| `traditional` | Traditional Chinese (lookup key) |
| `pinyin` | Pinyin; multiple readings joined with `\|` |
| `definitionsInEnglish` | Glosses joined with `\|` (frequency-sorted in source DB) |

Indexes: `idx_entries_simplified`, `idx_entries_traditional`.

This file is **not** downloaded or built during Gradle anymore.
