package com.nichi;

import quickfix.*;
import quickfix.Message;
import quickfix.MessageCracker;
import quickfix.MessageFactory;
import quickfix.field.*;
import quickfix.fix44.*;

import java.time.LocalTime;
import java.util.*;


import static com.nichi.StockInventory.invalidLimitOrders;
import static com.nichi.StockInventory.pendingBuyOrders;

public class ExecutorMain extends MessageCracker implements Application {

    private static final LocalTime MARKET_OPEN = LocalTime.of(9, 15);
    private static final LocalTime MARKET_CLOSE = LocalTime.of(18, 50);

    private static Acceptor acceptor;


    private static final String RESET = "\u001B[0m";
    private static final String GREEN = "\u001B[32m";
    private static final String YELLOW = "\u001B[33m";

    private static final String BRIGHT_RED = "\u001B[91m";

    private static final String GREY = "\u001B[90m";
    private static final String BURLYWOOD = "\u001B[38;5;180m";

    private boolean isMarketOpen() {
        LocalTime now = LocalTime.now();
        return !now.isBefore(MARKET_OPEN) && !now.isAfter(MARKET_CLOSE);
    }

    @Override
    public void onCreate(SessionID sessionID) { System.out.println("Session created: " + sessionID); }

    @Override
    public void onLogon(SessionID sessionID) { System.out.println("Logged in: " + sessionID); }

    @Override
    public void onLogout(SessionID sessionID) {
        System.out.println("Logged out: " + sessionID);
        cancelOrdersBySession(sessionID, this);
    }

    @Override
    public void toAdmin(Message message, SessionID sessionID) { System.out.println("To Admin: " + message); }

    @Override
    public void fromAdmin(Message message, SessionID sessionID)
            throws FieldNotFound, IncorrectDataFormat, IncorrectTagValue, RejectLogon {
        System.out.println("From Admin: " + message);
    }

    @Override
    public void toApp(Message message, SessionID sessionID) throws DoNotSend {
        System.out.println("To App: " + message);
    }

    @Override
    public void fromApp(Message message, SessionID sessionID)
            throws FieldNotFound, IncorrectDataFormat, IncorrectTagValue, UnsupportedMessageType {
        System.out.println("Received from client: " + message);
        try {
            crack(message, sessionID);
        }
        catch (Exception e) {
            e.printStackTrace();
        }
    }

    public static void main(String[] args) throws ConfigError {
        SessionSettings settings = new SessionSettings("C:\\Users\\nichiuser\\fixexecutor\\src\\main\\java\\executor.cfg");
        Application app = new ExecutorMain();
        MessageStoreFactory storeFactory = new FileStoreFactory(settings);
        LogFactory logFactory = new FileLogFactory(settings);
        MessageFactory messageFactory = new quickfix.fix44.MessageFactory();

        acceptor = new SocketAcceptor(app, storeFactory, settings, logFactory, messageFactory);
        acceptor.start();
        System.out.println("Executor started");

        new Timer(true).scheduleAtFixedRate(new TimerTask() {
            @Override
            public void run() {
                ExecutorMain exec = (ExecutorMain) app;
                if (!exec.isMarketOpen()) {
                    StockInventory.rejectAllPendingOrders("Market Closed");
                    StockInventory.rejectAllInvalidLimitOrders("Market Closed");
                }
            }
        }, 0, 60000);

        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            System.out.println("Executor shutting down...");
            StockInventory.rejectAllPendingOrders("Executor Stopped");
            StockInventory.rejectAllInvalidLimitOrders("Executor Stopped");
            acceptor.stop();
        }));
    }

    public void onMessage(MarketDataRequest request, SessionID sessionID)
            throws FieldNotFound, SessionNotFound {

        String mdReqID = request.getMDReqID().getValue();
        List<String> symbols = new ArrayList<>();

        for (int i = 1; i <= request.getNoRelatedSym().getValue(); i++) {
            Group symbolGroup = request.getGroup(i, NoRelatedSym.FIELD);
            symbols.add(symbolGroup.getString(Symbol.FIELD));
        }

        for (String symbol : symbols) {
            double price = StockInventory.getMarketPrice(symbol);
            int qty = StockInventory.getAvailableQty(symbol);
            double open= StockInventory.getOpenPrice(symbol);
            double high= StockInventory.getHighPrice(symbol);
            double low= StockInventory.getLowPrice(symbol);

            MarketDataSnapshotFullRefresh snapshot = new MarketDataSnapshotFullRefresh();
            snapshot.set(new MDReqID(mdReqID));
            snapshot.set(new Symbol(symbol));



            MarketDataSnapshotFullRefresh.NoMDEntries entry =
                    new MarketDataSnapshotFullRefresh.NoMDEntries();
            entry.set(new MDEntryType(MDEntryType.TRADE));
            entry.set(new MDEntryPx(price));
            entry.set(new MDEntrySize(qty));
            Map<Integer, Double> dmas = StockInventory.getDMAValues(symbol);
            entry.setDouble(9010, dmas.getOrDefault(5, 0.0));
            entry.setDouble(9011, dmas.getOrDefault(8, 0.0));
            entry.setDouble(9012, dmas.getOrDefault(13, 0.0));
            entry.setDouble(9013, dmas.getOrDefault(50, 0.0));
            entry.setDouble(9014, dmas.getOrDefault(200, 0.0));

            MarketDataSnapshotFullRefresh.NoMDEntries openEntry =
                    new MarketDataSnapshotFullRefresh.NoMDEntries();
            openEntry.set(new MDEntryType(MDEntryType.OPENING_PRICE)); // 4
            openEntry.set(new MDEntryPx(open));
            snapshot.addGroup(openEntry);
//            MarketDataSnapshotFullRefresh.NoMDEntries highEntry =
//                    new MarketDataSnapshotFullRefresh.NoMDEntries();
//            highEntry.set(new MDEntryType('H'));
//            highEntry.set(new MDEntryPx(high));
//            snapshot.addGroup(highEntry);
//
//
//            MarketDataSnapshotFullRefresh.NoMDEntries lowEntry =
//                    new MarketDataSnapshotFullRefresh.NoMDEntries();
//            lowEntry.set(new MDEntryType('L'));
//            lowEntry.set(new MDEntryPx(low));
//            snapshot.addGroup(lowEntry);
            MarketDataSnapshotFullRefresh.NoMDEntries highEntry =
                    new MarketDataSnapshotFullRefresh.NoMDEntries();
            highEntry.set(new MDEntryType(MDEntryType.TRADING_SESSION_HIGH_PRICE));
            highEntry.set(new MDEntryPx(high));
            snapshot.addGroup(highEntry);

            MarketDataSnapshotFullRefresh.NoMDEntries lowEntry =
                    new MarketDataSnapshotFullRefresh.NoMDEntries();
            lowEntry.set(new MDEntryType(MDEntryType.TRADING_SESSION_LOW_PRICE));
            lowEntry.set(new MDEntryPx(low));
            snapshot.addGroup(lowEntry);

            snapshot.addGroup(entry);



            try {
                Session.sendToTarget(snapshot, sessionID);
              //  System.out.println("Sent MarketDataSnapshot: " + symbol +
                //        " Price=" + price + " Qty=" + qty);
            } catch (SessionNotFound e) {
                e.printStackTrace();
            }

        }
    }


    public void onMessage(NewOrderSingle order, SessionID sessionID)
            throws FieldNotFound, UnsupportedMessageType, IncorrectTagValue, SessionNotFound {

        String clOrderId = order.getClOrdID().getValue();
        char side = order.getSide().getValue();
        int orderQty = (int) order.getOrderQty().getValue();
        String symbol = order.getSymbol().getValue();
        double clientPrice = order.getPrice().getValue();
        char ordType = order.isSetField(OrdType.FIELD) ? order.getOrdType().getValue() : OrdType.LIMIT;

        if (!isMarketOpen()) {
            ExecutionReport rejectReport = buildExecReport(order,
                    ExecType.REJECTED, OrdStatus.REJECTED,
                    0, orderQty, 0, "Rejected: Market Closed");
            Session.sendToTarget(rejectReport, sessionID);
            return;
        }

        double lastPrice = StockInventory.getMarketPrice(symbol);

        if (ordType == OrdType.MARKET) {
            if (clientPrice != lastPrice) {
                ExecutionReport rejectReport = buildExecReport(order,
                        ExecType.REJECTED, OrdStatus.REJECTED,
                        0, orderQty, 0,
                        "Rejected: Market order must match market price (" + lastPrice + ")");
                Session.sendToTarget(rejectReport, sessionID);
                return;
            }
        } else if (ordType == OrdType.LIMIT) {
            double lowerLimit = lastPrice * 0.9;
            double upperLimit = lastPrice * 1.1;

            if (clientPrice < lowerLimit || clientPrice > upperLimit) {
                StockInventory.addInvalidLimitOrder(symbol,
                        new StockInventory.PendingOrder(order, orderQty, clientPrice, sessionID, this));
                ExecutionReport pendReport = buildExecReport(order,
                        ExecType.PENDING_NEW, OrdStatus.PENDING_NEW,
                        0, orderQty, 0,
                        "Limit price out of 10% band, waiting for market to move (" + lowerLimit + " - " + upperLimit + ")");
                Session.sendToTarget(pendReport, sessionID);
                return;
            }

            if (side == Side.BUY && lastPrice >= clientPrice
                    || side == Side.SELL && lastPrice <= clientPrice) {
                StockInventory.addPendingOrder(symbol,
                        new StockInventory.PendingOrder(order, orderQty, clientPrice, sessionID, this));
                ExecutionReport pendReport = buildExecReport(order,
                        ExecType.PENDING_NEW, OrdStatus.PENDING_NEW,
                        0, orderQty, 0,
                        "Limit order pending (market=" + lastPrice + ", limit=" + clientPrice + ")");
                Session.sendToTarget(pendReport, sessionID);
                return;
            }
        }

        ExecutionReport execReport;
        if (side == Side.BUY || side == '1') {
            int available = StockInventory.getAvailableQty(symbol);
            if (available <= 0) {
                StockInventory.addPendingOrder(symbol,
                        new StockInventory.PendingOrder(order, orderQty, clientPrice, sessionID, this));
                execReport = buildExecReport(order, ExecType.PENDING_NEW, OrdStatus.PENDING_NEW,
                        0, orderQty, 0, "No stock available, added to pending orders");
            } else if (orderQty <= available) {
                StockInventory.updateStock(symbol, -orderQty);
                execReport = buildExecReport(order, ExecType.FILL, OrdStatus.FILLED,
                        orderQty, 0, clientPrice, "Order fully filled");
            } else {
                int filledQty = available;
                int remaining = orderQty - available;
                StockInventory.updateStock(symbol, -filledQty);
                StockInventory.addPendingOrder(symbol,
                        new StockInventory.PendingOrder(order, remaining, clientPrice, sessionID, this));
                execReport = buildExecReport(order, ExecType.PARTIAL_FILL, OrdStatus.PARTIALLY_FILLED,
                        filledQty, remaining, clientPrice, "Partial fill, remaining added to pending");
            }
        } else if (side == Side.SELL || side == '2') {
            StockInventory.updateStock(symbol, orderQty);
            execReport = buildExecReport(order, ExecType.FILL, OrdStatus.FILLED,
                    orderQty, 0, clientPrice, "Sell order executed");
        } else {
            execReport = buildExecReport(order, ExecType.REJECTED, OrdStatus.REJECTED,
                    0, 0, 0, "Unknown side");
        }

        Session.sendToTarget(execReport, sessionID);
    }

    public static void cancelOrdersBySession(SessionID sessionID, ExecutorMain execMain) {
        for (Iterator<Map.Entry<String, Queue<StockInventory.PendingOrder>>> it = pendingBuyOrders.entrySet().iterator(); it.hasNext();) {
            Map.Entry<String, Queue<StockInventory.PendingOrder>> entry = it.next();
            Queue<StockInventory.PendingOrder> queue = entry.getValue();
            Iterator<StockInventory.PendingOrder> qIt = queue.iterator();

            while (qIt.hasNext()) {
                StockInventory.PendingOrder po = qIt.next();
                if (po.sessionID.equals(sessionID)) {
                    try {
                        ExecutionReport cancelReport = execMain.buildExecReport(
                                po.order,
                                ExecType.CANCELED,
                                OrdStatus.CANCELED,
                                0, po.orderQty,
                                0,
                                "Order canceled because client disconnected"
                        );
                        Session.sendToTarget(cancelReport, po.sessionID);
                    } catch (Exception e) {
                        e.printStackTrace();
                    }
                    qIt.remove();
                }
            }
        }

        for (Iterator<Map.Entry<String, Queue<StockInventory.PendingOrder>>> it = invalidLimitOrders.entrySet().iterator(); it.hasNext();) {
            Map.Entry<String, Queue<StockInventory.PendingOrder>> entry = it.next();
            Queue<StockInventory.PendingOrder> queue = entry.getValue();
            Iterator<StockInventory.PendingOrder> qIt = queue.iterator();

            while (qIt.hasNext()) {
                StockInventory.PendingOrder po = qIt.next();
                if (po.sessionID.equals(sessionID)) {
                    try {
                        ExecutionReport cancelReport = execMain.buildExecReport(
                                po.order,
                                ExecType.CANCELED,
                                OrdStatus.CANCELED,
                                0, po.orderQty,
                                0,
                                "Invalid limit order canceled because client disconnected"
                        );
                        Session.sendToTarget(cancelReport, po.sessionID);
                    } catch (Exception e) {
                        e.printStackTrace();
                    }
                    qIt.remove();
                }
            }
        }
    }

    public void onMessage(OrderCancelRequest cancel, SessionID sessionID)
            throws FieldNotFound, UnsupportedMessageType, IncorrectTagValue, SessionNotFound {

        String origClOrdId = cancel.getOrigClOrdID().getValue();
        String clOrdId = cancel.getClOrdID().getValue();
        String symbol = cancel.getSymbol().getValue();
        char side = cancel.getSide().getValue();

        boolean canceled = StockInventory.cancelPendingOrder(symbol, origClOrdId);

        ExecutionReport execReport;
        if (canceled) {
            execReport = new ExecutionReport(
                    new OrderID("ORD" + System.currentTimeMillis()),
                    new ExecID("exec" + System.nanoTime()),
                    new ExecType(ExecType.CANCELED),
                    new OrdStatus(OrdStatus.CANCELED),
                    new Side(side),
                    new LeavesQty(0),
                    new CumQty(0),
                    new AvgPx(0)
            );
            execReport.set(new ClOrdID(clOrdId));
            execReport.set(new OrigClOrdID(origClOrdId));
            execReport.set(new Symbol(symbol));
            execReport.set(new Text("Order canceled successfully"));
        } else {
            execReport = new ExecutionReport(
                    new OrderID("ORD" + System.currentTimeMillis()),
                    new ExecID("exec" + System.nanoTime()),
                    new ExecType(ExecType.REJECTED),
                    new OrdStatus(OrdStatus.REJECTED),
                    new Side(side),
                    new LeavesQty(0),
                    new CumQty(0),
                    new AvgPx(0)
            );
            execReport.set(new ClOrdID(clOrdId));
            execReport.set(new OrigClOrdID(origClOrdId));
            execReport.set(new Symbol(symbol));
            execReport.set(new Text("Cancel failed: Order not found or already executed"));
        }

        Session.sendToTarget(execReport, sessionID);
    }
    public void onMessage(OrderCancelReplaceRequest replace, SessionID sessionID)
            throws FieldNotFound, UnsupportedMessageType, IncorrectTagValue, SessionNotFound {

        String origClOrdId = replace.getOrigClOrdID().getValue();
        String newClOrdId = replace.getClOrdID().getValue();
        String symbol = replace.getSymbol().getValue();
        int newQty = (int) replace.getOrderQty().getValue();
        double newPrice = replace.getPrice().getValue();

        if (!isMarketOpen()) {
            ExecutionReport rejectReport = buildExecReport(
                    replace, ExecType.REJECTED, OrdStatus.REJECTED,
                    0, newQty, 0, "Replace rejected: Market Closed"
            );
            Session.sendToTarget(rejectReport, sessionID);
            return;
        }

        boolean replaced = StockInventory.replacePendingOrder(symbol, origClOrdId, newQty, newPrice);

        ExecutionReport execReport;
        if (replaced) {
            execReport = buildExecReport(
                    replace, ExecType.PENDING_NEW, OrdStatus.PENDING_NEW,
                    0, newQty, newPrice, "Order replaced successfully"
            );
        } else {
            execReport = buildExecReport(
                    replace, ExecType.REJECTED, OrdStatus.REJECTED,
                    0, newQty, newPrice, "Replace failed: original order not found"
            );
        }

        Session.sendToTarget(execReport, sessionID);
    }
    public ExecutionReport buildExecReport(NewOrderSingle order,
                                           char execType, char ordStatus,
                                           int cumQty, int leavesQty,
                                           double avgPx, String text)
            throws FieldNotFound {

        String statusColor;
        switch (execType) {
            case ExecType.FILL:
                statusColor = GREEN + "[FILLED]" + RESET;
                break;
            case ExecType.PARTIAL_FILL:
                statusColor = YELLOW + "[PARTIAL_FILL]" + RESET;
                break;
            case ExecType.PENDING_NEW:
                statusColor = BURLYWOOD + "[PENDING]" + RESET;
                break;
            case ExecType.CANCELED:
                statusColor =GREY+ "[CANCELED]" + RESET;
                break;
            case ExecType.REJECTED:
                statusColor = BRIGHT_RED + "[REJECTED]" + RESET;
                break;
            default:
                statusColor = "[STATUS]";
        }

        String finalText = statusColor + " " + (text != null ? text : "");

        ExecutionReport execReport = new ExecutionReport(
                new OrderID("ORD" + System.currentTimeMillis()),
                new ExecID("exec" + System.nanoTime()),
                new ExecType(execType),
                new OrdStatus(ordStatus),
                new Side(order.getSide().getValue()),
                new LeavesQty(leavesQty),
                new CumQty(cumQty),
                new AvgPx(avgPx)
        );
        execReport.set(order.getClOrdID());
        execReport.set(order.getSymbol());
        execReport.set(new Text(finalText));


       // execReport.setString(9001, "Order " + (cumQty == leavesQty ? "PARTIAL" : "FILLED"));
        execReport.setDouble(9002, StockInventory.getMarketPrice(order.getSymbol().getValue()));
        execReport.setInt(9003, leavesQty);
        execReport.setInt(9004, StockInventory.getAvailableQty(order.getSymbol().getValue()));
        execReport.setString(9005, text);
        execReport.setString(9007, (leavesQty == 0 ? 100 : (cumQty * 100 / (cumQty + leavesQty))) + "%");
        return execReport;
    }

    public ExecutionReport buildExecReport(OrderCancelReplaceRequest order,
                                           char execType, char ordStatus,
                                           int cumQty, int leavesQty,
                                           double avgPx, String text)
            throws FieldNotFound {

        String statusColor;
        switch (execType) {
            case ExecType.FILL:
                statusColor = GREEN + "[FILLED]" + RESET;
                break;
            case ExecType.PARTIAL_FILL:
                statusColor = YELLOW + "[PARTIAL_FILL]" + RESET;
                break;
            case ExecType.PENDING_NEW:
                statusColor = BURLYWOOD + "[PENDING]" + RESET;
                break;
            case ExecType.CANCELED:
                statusColor = GREY + "[CANCELED]" + RESET;
                break;
            case ExecType.REJECTED:
                statusColor = BRIGHT_RED + "[REJECTED]" + RESET;
                break;
            default:
                statusColor = "[STATUS]";
        }

        String finalText = statusColor + " " + (text != null ? text : "");

        ExecutionReport execReport = new ExecutionReport(
                new OrderID("ORD" + System.currentTimeMillis()),
                new ExecID("exec" + System.nanoTime()),
                new ExecType(execType),
                new OrdStatus(ordStatus),
                new Side(order.getSide().getValue()),
                new LeavesQty(leavesQty),
                new CumQty(cumQty),
                new AvgPx(avgPx)
        );

        execReport.set(order.getClOrdID());
        execReport.set(order.getOrigClOrdID());
        execReport.set(order.getSymbol());
        execReport.set(new Text(finalText));

        execReport.setDouble(9002, StockInventory.getMarketPrice(order.getSymbol().getValue()));
        execReport.setInt(9003, leavesQty);
        execReport.setInt(9004, StockInventory.getAvailableQty(order.getSymbol().getValue()));
        execReport.setString(9005, text);
        execReport.setString(9007, (leavesQty == 0 ? 100 : (cumQty * 100 / (cumQty + leavesQty))) + "%");

        return execReport;
    }
}


