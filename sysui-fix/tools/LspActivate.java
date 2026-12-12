import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;

import java.io.File;
import java.util.HashSet;
import java.util.Set;

/**
 * Configure or verify this module's LSPosed database entry.
 *
 * Run as root with app_process:
 * LspActivate <configure|check> <module-package> <installed-apk-path> <database-path>
 *
 * A successful database update is configuration evidence only. The module must
 * independently report successful hook installation after LSPosed loads it.
 */
public final class LspActivate {
    private static final String[] FRAMEWORK_SCOPES = {"system", "android"};

    private LspActivate() {
    }

    public static void main(String[] args) {
        try {
            run(args);
        } catch (Exception error) {
            System.err.println("CONFIG_FAIL " + error.getClass().getSimpleName() + ": "
                    + error.getMessage());
            System.exit(1);
        }
    }

    private static void run(String[] args) throws Exception {
        if (args.length != 4 || (!"configure".equals(args[0]) && !"check".equals(args[0]))) {
            throw new IllegalArgumentException(
                    "Usage: LspActivate <configure|check> <package> <apk-path> <db-path>");
        }
        boolean configure = "configure".equals(args[0]);
        String packageName = args[1];
        String apkPath = args[2];
        String databasePath = args[3];
        if (!packageName.matches("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+")) {
            throw new IllegalArgumentException("Invalid module package");
        }
        File apk = new File(apkPath);
        if (!apk.isAbsolute() || !apk.isFile() || !apk.canRead()) {
            throw new IllegalArgumentException("Module APK is not a readable absolute path");
        }
        if (!new File(databasePath).isFile()) {
            throw new IllegalArgumentException("Existing LSPosed database required");
        }

        int mode = configure ? SQLiteDatabase.OPEN_READWRITE : SQLiteDatabase.OPEN_READONLY;
        try (SQLiteDatabase database = SQLiteDatabase.openDatabase(databasePath, null, mode)) {
            Set<String> moduleColumns = columns(database, "modules");
            requireColumns(moduleColumns, "modules", "mid", "module_pkg_name", "apk_path");
            requireColumns(columns(database, "scope"), "scope", "mid", "app_pkg_name", "user_id");
            boolean hasEnabled = moduleColumns.contains("enabled");

            if (configure) {
                database.beginTransaction();
                try {
                    int moduleId = findModule(database, packageName);
                    if (moduleId < 0) {
                        String sql = hasEnabled
                                ? "INSERT INTO modules(module_pkg_name,apk_path,enabled) VALUES(?,?,1)"
                                : "INSERT INTO modules(module_pkg_name,apk_path) VALUES(?,?)";
                        database.execSQL(sql, new Object[]{packageName, apkPath});
                        moduleId = findModule(database, packageName);
                    } else {
                        String sql = hasEnabled
                                ? "UPDATE modules SET apk_path=?,enabled=1 WHERE mid=?"
                                : "UPDATE modules SET apk_path=? WHERE mid=?";
                        database.execSQL(sql, new Object[]{apkPath, moduleId});
                    }
                    if (moduleId < 0) {
                        throw new IllegalStateException("Module row was not created");
                    }
                    for (String scope : FRAMEWORK_SCOPES) {
                        database.execSQL(
                                "INSERT OR IGNORE INTO scope(mid,app_pkg_name,user_id) VALUES(?,?,0)",
                                new Object[]{moduleId, scope});
                    }
                    verify(database, packageName, apkPath, hasEnabled);
                    database.setTransactionSuccessful();
                } finally {
                    database.endTransaction();
                }
            }
            int moduleId = verify(database, packageName, apkPath, hasEnabled);
            System.out.println((configure ? "CONFIG_OK" : "CHECK_OK") + " mid=" + moduleId);
        }
    }

    private static int verify(SQLiteDatabase database, String packageName, String apkPath,
            boolean hasEnabled) {
        String sql = hasEnabled
                ? "SELECT mid,apk_path,enabled FROM modules WHERE module_pkg_name=?"
                : "SELECT mid,apk_path FROM modules WHERE module_pkg_name=?";
        int moduleId;
        try (Cursor row = database.rawQuery(sql, new String[]{packageName})) {
            if (!row.moveToFirst()) {
                throw new IllegalStateException("Module is not configured");
            }
            moduleId = row.getInt(0);
            if (!apkPath.equals(row.getString(1))) {
                throw new IllegalStateException("Module APK path does not match");
            }
            if (hasEnabled && row.getInt(2) != 1) {
                throw new IllegalStateException("Module is disabled");
            }
            if (row.moveToNext()) {
                throw new IllegalStateException("Duplicate module rows");
            }
        }
        for (String scope : FRAMEWORK_SCOPES) {
            try (Cursor row = database.rawQuery(
                    "SELECT COUNT(*) FROM scope WHERE mid=? AND app_pkg_name=? AND user_id=0",
                    new String[]{String.valueOf(moduleId), scope})) {
                if (!row.moveToFirst() || row.getInt(0) != 1) {
                    throw new IllegalStateException("Missing framework scope: " + scope);
                }
            }
        }
        return moduleId;
    }

    private static int findModule(SQLiteDatabase database, String packageName) {
        try (Cursor row = database.rawQuery(
                "SELECT mid FROM modules WHERE module_pkg_name=?", new String[]{packageName})) {
            if (!row.moveToFirst()) {
                return -1;
            }
            int moduleId = row.getInt(0);
            if (row.moveToNext()) {
                throw new IllegalStateException("Duplicate module rows");
            }
            return moduleId;
        }
    }

    private static Set<String> columns(SQLiteDatabase database, String table) {
        Set<String> result = new HashSet<>();
        try (Cursor rows = database.rawQuery("PRAGMA table_info(" + table + ")", null)) {
            int nameColumn = rows.getColumnIndex("name");
            if (nameColumn < 0) {
                throw new IllegalStateException("Cannot inspect table: " + table);
            }
            while (rows.moveToNext()) {
                result.add(rows.getString(nameColumn));
            }
        }
        return result;
    }

    private static void requireColumns(Set<String> columns, String table, String... required) {
        for (String name : required) {
            if (!columns.contains(name)) {
                throw new IllegalStateException("Unsupported LSPosed schema: " + table + "." + name);
            }
        }
    }
}
