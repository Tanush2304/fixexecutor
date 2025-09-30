package com.nichi;

import io.github.cdimascio.dotenv.Dotenv;
import quickfix.FieldNotFound;
import quickfix.Session;
import quickfix.SessionID;
import quickfix.field.ExecType;
import quickfix.field.OrdStatus;
import quickfix.field.Side;
import quickfix.fix44.NewOrderSingle;
import quickfix.fix44.ExecutionReport;

import java.sql.*;
import java.util.*;
import java.util.concurrent.*;

public class StockInventory {


    private static final Map<String, Integer> stockMap = new ConcurrentHashMap<>();

    private static final Map<String, Double> priceMap = new ConcurrentHashMap<>();

    private static final Map<String, Map<Integer, Double>> dmaMap = new ConcurrentHashMap<>();
    private static final Map<String, Double> openPriceMap = new ConcurrentHashMap<>();
    private static final Map<String, Double> highPriceMap = new ConcurrentHashMap<>();
    private static final Map<String, Double> lowPriceMap  = new ConcurrentHashMap<>();


    public static final Map<String, Queue<PendingOrder>> pendingBuyOrders = new ConcurrentHashMap<>();
    public static final Map<String, Queue<PendingOrder>> invalidLimitOrders = new ConcurrentHashMap<>();


    private static final Map<String, Integer> dirtyStocks = new ConcurrentHashMap<>();

    private static Connection connection;

    static {
        try {
            Dotenv dotenv = Dotenv.load();
            String url = dotenv.get("DB_URL");
            String user = dotenv.get("DB_USER");
            String pass = dotenv.get("DB_PASSWORD");

            connection = DriverManager.getConnection(url, user, pass);

            PreparedStatement stmt = connection.prepareStatement(
                    "SELECT symbol, quantity, price, dma5, dma8, dma13, dma50, dma200,open, high, low FROM stock_inventory");
            ResultSet rs = stmt.executeQuery();
            while (rs.next()) {
                String symbol = rs.getString("symbol");
                int qty = rs.getInt("quantity");
                double price = rs.getDouble("price");
                openPriceMap.put(symbol, rs.getDouble("open"));
                highPriceMap.put(symbol, rs.getDouble("high"));
                lowPriceMap.put(symbol, rs.getDouble("low"));

                stockMap.put(symbol, qty);
                priceMap.put(symbol, price);

                pendingBuyOrders.put(symbol, new ConcurrentLinkedQueue<>());
                invalidLimitOrders.put(symbol, new ConcurrentLinkedQueue<>());

                Map<Integer, Double> dmas = new HashMap<>();
                dmas.put(5, rs.getDouble("dma5"));
                dmas.put(8, rs.getDouble("dma8"));
                dmas.put(13, rs.getDouble("dma13"));
                dmas.put(50, rs.getDouble("dma50"));
                dmas.put(200, rs.getDouble("dma200"));
                dmaMap.put(symbol, dmas);
            }


            ScheduledExecutorService scheduler = Executors.newScheduledThreadPool(1);
            scheduler.scheduleAtFixedRate(StockInventory::flushToDB, 5, 5, TimeUnit.SECONDS);

        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    public static synchronized int getAvailableQty(String symbol) {
        return stockMap.getOrDefault(symbol, 0);
    }

    public static synchronized double getMarketPrice(String symbol) {
        return priceMap.getOrDefault(symbol, 0.0);
    }

    public static synchronized double getDMA(String symbol, int period) {
        return dmaMap.getOrDefault(symbol, Collections.emptyMap()).getOrDefault(period, 0.0);
    }

    public static synchronized Map<Integer, Double> getDMAValues(String symbol) {
        return dmaMap.getOrDefault(symbol, Collections.emptyMap());
    }

    public static synchronized double getOpenPrice(String symbol) {
        return openPriceMap.getOrDefault(symbol, 0.0);
    }

    public static synchronized double getHighPrice(String symbol) {
        return highPriceMap.getOrDefault(symbol, 0.0);
    }

    public static synchronized double getLowPrice(String symbol) {
        return lowPriceMap.getOrDefault(symbol, 0.0);
    }

    public static synchronized void updateStock(String symbol, int qtyChange) throws FieldNotFound {
        int newQty = stockMap.getOrDefault(symbol, 0) + qtyChange;
        stockMap.put(symbol, newQty);

        dirtyStocks.put(symbol, newQty);

        processInvalidLimitOrders(symbol);
        processPendingOrders(symbol);
    }

    private static synchronized void flushToDB() {
        if (dirtyStocks.isEmpty()) return;

        try {
            PreparedStatement stmt = connection.prepareStatement(
                    "UPDATE stock_inventory SET quantity=?, open=?, high=?, low=? WHERE symbol=?");
            for (String symbol : dirtyStocks.keySet()) {
                stmt.setInt(1, stockMap.getOrDefault(symbol, 0));
                stmt.setDouble(2, openPriceMap.getOrDefault(symbol, 0.0));
                stmt.setDouble(3, highPriceMap.getOrDefault(symbol, 0.0));
                stmt.setDouble(4, lowPriceMap.getOrDefault(symbol, 0.0));
                stmt.setString(5, symbol);
                stmt.addBatch();
            }
            stmt.executeBatch();
            dirtyStocks.clear();
        } catch (SQLException e) {
            e.printStackTrace();
        }
    }


    public static synchronized void addPendingOrder(String symbol, PendingOrder order) {
        pendingBuyOrders.get(symbol).add(order);
    }

    public static synchronized void addInvalidLimitOrder(String symbol, PendingOrder order) throws FieldNotFound {
        invalidLimitOrders.get(symbol).add(order);
        System.out.println("Added invalid limit order: " + order.order.getClOrdID().getValue() + " for " + symbol);
    }

    public static synchronized boolean cancelPendingOrder(String symbol, String origClOrdId) throws FieldNotFound {
        Queue<PendingOrder> queue = pendingBuyOrders.get(symbol);
        if (queue == null) return false;

        Iterator<PendingOrder> it = queue.iterator();
        while (it.hasNext()) {
            PendingOrder po = it.next();
            if (po.order.getClOrdID().getValue().equals(origClOrdId)) {
                it.remove();
                System.out.println("Order canceled successfully: " + origClOrdId);
                return true;
            }
        }
        return false;
    }

    private static synchronized void processPendingOrders(String symbol) throws FieldNotFound {
        Queue<PendingOrder> queue = pendingBuyOrders.get(symbol);
        if (queue == null) return;

        int available = getAvailableQty(symbol);
        Iterator<PendingOrder> it = queue.iterator();

        while (it.hasNext() && available > 0) {
            PendingOrder po = it.next();
            int qty = po.orderQty;

            ExecutionReport execReport;
            if (qty <= available) {
                updateStock(symbol, -qty);
                execReport = po.executor.buildExecReport(po.order,
                        ExecType.FILL, OrdStatus.FILLED,
                        qty, 0, po.price, "Auto fill pending order");
                it.remove();
            } else {
                updateStock(symbol, -available);
                execReport = po.executor.buildExecReport(po.order,
                        ExecType.PARTIAL_FILL, OrdStatus.PARTIALLY_FILLED,
                        available, qty - available, po.price, "Auto partial fill");
                po.orderQty = qty - available;
                available = 0;
            }

            try {
                Session.sendToTarget(execReport, po.sessionID);
            } catch (Exception e) {
                e.printStackTrace();
            }

            available = getAvailableQty(symbol);
        }
    }

    public static synchronized void processInvalidLimitOrders(String symbol) throws FieldNotFound {
        Queue<PendingOrder> queue = invalidLimitOrders.get(symbol);
        if (queue == null) return;

        double lastPrice = getMarketPrice(symbol);
        Iterator<PendingOrder> it = queue.iterator();

        while (it.hasNext()) {
            PendingOrder po = it.next();
            double lowerLimit = po.price * 0.9;
            double upperLimit = po.price * 1.1;

            boolean canExecute = (po.order.getSide().getValue() == Side.BUY && lastPrice <= po.price)
                    || (po.order.getSide().getValue() == Side.SELL && lastPrice >= po.price);

            if (lastPrice >= lowerLimit && lastPrice <= upperLimit && canExecute) {
                addPendingOrder(symbol, po);
                it.remove();
                System.out.println("Invalid limit order moved to pending: " + po.order.getClOrdID().getValue());
            }
        }
    }

    public static synchronized boolean replacePendingOrder(String symbol, String origClOrdId, int newQty, double newPrice) throws FieldNotFound {
        Queue<PendingOrder> queue = pendingBuyOrders.get(symbol);
        if (queue != null) {
            for (PendingOrder po : queue) {
                if (po.order.getClOrdID().getValue().equals(origClOrdId)) {
                    po.orderQty = newQty;
                    po.price = newPrice;
                    System.out.println("Pending order replaced: " + origClOrdId + " -> Qty: " + newQty + ", Price: " + newPrice);
                    return true;
                }
            }
        }

        Queue<PendingOrder> invQueue = invalidLimitOrders.get(symbol);
        if (invQueue != null) {
            for (PendingOrder po : invQueue) {
                if (po.order.getClOrdID().getValue().equals(origClOrdId)) {
                    po.orderQty = newQty;
                    po.price = newPrice;
                    System.out.println("Invalid limit order replaced: " + origClOrdId + " -> Qty: " + newQty + ", Price: " + newPrice);
                    return true;
                }
            }
        }

        return false;
    }

    public static synchronized void rejectAllPendingOrders(String reason) {
        for (Queue<PendingOrder> queue : pendingBuyOrders.values()) {
            queue.forEach(po -> {
                try {
                    ExecutionReport rejectReport = po.executor.buildExecReport(
                            po.order, ExecType.REJECTED, OrdStatus.REJECTED,
                            0, po.orderQty, 0, "Rejected: " + reason);
                    Session.sendToTarget(rejectReport, po.sessionID);
                } catch (Exception e) { e.printStackTrace(); }
            });
            queue.clear();
        }
    }

    public static synchronized void rejectAllInvalidLimitOrders(String reason) {
        for (Queue<PendingOrder> queue : invalidLimitOrders.values()) {
            queue.forEach(po -> {
                try {
                    ExecutionReport rejectReport = po.executor.buildExecReport(
                            po.order, ExecType.REJECTED, OrdStatus.REJECTED,
                            0, po.orderQty, 0, "Rejected (Invalid Limit): " + reason);
                    Session.sendToTarget(rejectReport, po.sessionID);
                } catch (Exception e) { e.printStackTrace(); }
            });
            queue.clear();
        }

    }

    public static class PendingOrder {
        public NewOrderSingle order;
        public int orderQty;
        public double price;
        public SessionID sessionID;
        public ExecutorMain executor;

        public PendingOrder(NewOrderSingle order, int orderQty, double price, SessionID sessionID, ExecutorMain executor) {
            this.order = order;
            this.orderQty = orderQty;
            this.price = price;
            this.sessionID = sessionID;
            this.executor = executor;
        }
    }
}
