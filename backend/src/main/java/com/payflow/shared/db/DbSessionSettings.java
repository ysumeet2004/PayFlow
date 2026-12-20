package com.payflow.shared.db;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.UUID;

public final class DbSessionSettings {

    private static final String SQL = "select set_config('app.company_id', ?, true), set_config('app.user_id', ?, true), "
            + "set_config('app.employee_id', ?, true), set_config('app.scope', ?, true)";

    private DbSessionSettings() {
    }

    public static void apply(Connection connection, DbContext context) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(SQL)) {
            statement.setString(1, text(context.companyId()));
            statement.setString(2, text(context.userId()));
            statement.setString(3, text(context.employeeId()));
            statement.setString(4, context.selfScope() ? "SELF" : "");
            statement.execute();
        }
    }

    private static String text(UUID id) {
        return id == null ? "" : id.toString();
    }
}
