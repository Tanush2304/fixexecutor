package com.nichi;

import quickfix.*;
import quickfix.field.*;
import quickfix.fix44.ExecutionReport;
import quickfix.fix44.NewOrderSingle;

public class ExecutorMain extends MessageCracker implements Application {

        @Override
        public void onCreate(SessionID sessionID) {
                System.out.println("sessionID =sucessfull " + sessionID);
        }

        @Override
        public void onLogon(SessionID sessionID) {
                System.out.println(sessionID);
        }

        @Override
        public void onLogout(SessionID sessionID) {
                System.out.println(sessionID);
        }

        @Override
        public void toAdmin(Message message, SessionID sessionID) {
                System.out.println(message);
        }

        @Override
        public void fromAdmin(Message message, SessionID sessionID)
                throws FieldNotFound, IncorrectDataFormat, IncorrectTagValue, RejectLogon {
                System.out.println(message);
        }

        @Override
        public void toApp(Message message, SessionID sessionID) throws DoNotSend {
                System.out.println(message);
        }

        @Override
        public void fromApp(Message message, SessionID sessionID)
                throws FieldNotFound, IncorrectDataFormat, IncorrectTagValue, UnsupportedMessageType {
                System.out.println("Received from client " + message);
                crack(message, sessionID);
        }

        public static void main(String[] args) throws ConfigError {
                SessionSettings settings = new SessionSettings("C:\\Users\\nichiuser\\fixexecutor\\src\\main\\java\\executor.cfg");
                Application app = new ExecutorMain();
                MessageStoreFactory storeFactory = new FileStoreFactory(settings);
                LogFactory logFactory = new FileLogFactory(settings);
                MessageFactory messageFactory = new quickfix.fix44.MessageFactory();
                Acceptor acceptor = new SocketAcceptor(app, storeFactory, settings, logFactory, messageFactory);
                acceptor.start();
                System.out.println("Executor started");
        }


        public void onMessage(NewOrderSingle order, SessionID sessionID)
                throws FieldNotFound, UnsupportedMessageType, IncorrectTagValue, SessionNotFound {

                String clOrderId = order.getClOrdID().getValue();
                char side = order.getSide().getValue();
                int orderQty = (int) order.getOrderQty().getValue();
                String symbol = order.getSymbol().getValue();
                double price = order.getPrice().getValue();

                System.out.printf("Order: ID=%s Symbol=%s Side=%s Qty=%d Price=%.2f%n",
                        clOrderId, symbol, side, orderQty, price);

                int available = StockInventory.getAvailableQty(symbol);
                ExecutionReport execReport;

                if (side == Side.BUY) {

                        if (available == 0) {
                                execReport = buildExecReport(order, ExecType.REJECTED, OrdStatus.REJECTED, 0, 0, 0, "No stock available");
                        } else if (orderQty > available) {
                                StockInventory.updateStock(symbol, -available);
                                execReport = buildExecReport(order, ExecType.PARTIAL_FILL, OrdStatus.PARTIALLY_FILLED,
                                        available, orderQty - available, price, null);
                        } else {
                                StockInventory.updateStock(symbol, -orderQty);
                                execReport = buildExecReport(order, ExecType.FILL, OrdStatus.FILLED,
                                        orderQty, 0, price, null);
                        }
                } else if (side == Side.SELL) {

                        StockInventory.updateStock(symbol, orderQty);


                        execReport = buildExecReport(order, ExecType.FILL, OrdStatus.FILLED,
                                orderQty, 0, price, null);
                } else {
                        execReport = buildExecReport(order, ExecType.REJECTED, OrdStatus.REJECTED, 0, 0, 0, "Unknown side");
                }

                Session.sendToTarget(execReport, sessionID);
                System.out.println("ExecutionReport sent: " + execReport);
        }

        private ExecutionReport buildExecReport(NewOrderSingle order,
                                                char execType, char ordStatus,
                                                int cumQty, int leavesQty,
                                                double avgPx, String text)
                throws FieldNotFound {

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
                if (text != null) {
                        execReport.set(new Text(text));
                }
                return execReport;
        }
}
