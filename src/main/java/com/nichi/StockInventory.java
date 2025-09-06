package com.nichi;

import io.github.cdimascio.dotenv.Dotenv;
import java.sql.*;
import java.util.HashMap;
import java.util.Map;

public class StockInventory {
    private static final Map<String, Integer> stockMap = new HashMap<>();
    private static Connection connection;

    static {
        try {
            Dotenv dotenv = Dotenv.load();
            String url = dotenv.get("DB_URL");
            String user = dotenv.get("DB_USER");
            String pass = dotenv.get("DB_PASSWORD");

            connection = DriverManager.getConnection(url, user, pass);

            PreparedStatement stmt = connection.prepareStatement(
                    "SELECT symbol, quantity FROM stock_inventory");
            ResultSet rs = stmt.executeQuery();
            while (rs.next()) {
                stockMap.put(rs.getString("symbol"), rs.getInt("quantity"));
            }
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    public static int getAvailableQty(String symbol) {
        return stockMap.getOrDefault(symbol, 0);
    }

    public static void updateStock(String symbol, int qtyChange) {
        int current = getAvailableQty(symbol);
        int newQty = current + qtyChange;
        stockMap.put(symbol, newQty);

        try {
            PreparedStatement stmt = connection.prepareStatement(
                    "UPDATE stock_inventory SET quantity=? WHERE symbol=?");
            stmt.setInt(1, newQty);
            stmt.setString(2, symbol);
            stmt.executeUpdate();
        } catch (SQLException e) {
            e.printStackTrace();
        }
    }
}
