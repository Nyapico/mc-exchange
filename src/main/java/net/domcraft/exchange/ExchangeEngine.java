package net.domcraft.exchange;

import java.sql.SQLException;
import java.time.*;

/** Purchases run synchronously on the server thread. Only ledger failures stop all buyers. */
public final class ExchangeEngine {
    public interface Ports {
        default String persistenceIssue(String player){return null;}
        boolean permitted(String player,Catalog.Product p);
        boolean canReceive(String player,byte[] item,int quantity);
        boolean canPay(String player,long yen);
        boolean debit(String player,long yen);
        /** Build the exact inventory mutation before debit; run it immediately after Vault success. */
        Runnable prepareDelivery(String player,byte[] item,int quantity);
    }
    private final Ledger ledger;
    private final Ports ports;
    private boolean healthy=true;
    public ExchangeEngine(Ledger ledger,Ports ports){this.ledger=ledger;this.ports=ports;}
    public boolean healthy(){return healthy;}
    public synchronized String buy(String player,String nonce,Catalog catalog,Catalog.Product p,byte[] item) throws Exception {
        if(!healthy) throw new IllegalStateException("exchange stopped after ledger error");
        if(p==null || !p.equals(catalog.products().get(p.id())) || item==null || item.length==0) return "商品が登録されていません。";
        Ledger.Tx t=null;
        boolean debitStarted=false;
        try {
            String issue=ports.persistenceIssue(player);
            if(issue!=null)return "データ同期を確認してください（"+issue+"）。交換は行いません。";
            if(!ports.permitted(player,p)) return "権限がありません。";
            if(!ports.canReceive(player,item,p.quantity())) return "持ち物に全数量を収納できません。";
            if(!ports.canPay(player,p.price())) return "残高不足、または通貨サービスが利用できません。";
            Runnable delivery=ports.prepareDelivery(player,item,p.quantity());
            t=ledger.reserve(player,nonce,catalog,p,item,LocalDate.now(ZoneId.of("Asia/Tokyo")).toString());
            if(ports.persistenceIssue(player)!=null || !ports.permitted(player,p) || !ports.canReceive(player,item,p.quantity())) {
                ledger.cancelPrepared(t.id());return "購入条件が変わりました。";
            }
            ledger.transition(t.id(),"PREPARED","DEBIT_INTENT","Vault debit and immediate inventory mutation");
            debitStarted=true;
            if(!ports.debit(player,p.price())) {
                ledger.cancelUnpaid(t.id());return "出金に失敗しました。交換は行いません。";
            }
            // No DB call, future, wait or scheduler between debit and inventory mutation.
            delivery.run();
            ledger.transition(t.id(),"DEBIT_INTENT","DELIVERED","Vault success; inventory applied on server thread");
            return "交換しました。取引番号: "+t.id();
        } catch(Exception e) {
            if(t==null && e instanceof SQLException &&
                (String.valueOf(e.getMessage()).contains("daily limit") || String.valueOf(e.getMessage()).contains("sold out") || String.valueOf(e.getMessage()).contains("pending or HOLD") || String.valueOf(e.getMessage()).contains("UNIQUE constraint")))
                return "在庫・日次上限・保留取引・確認番号を確認してください。";
            if(e instanceof SQLException)healthy=false;
            if(t!=null) {
                try {
                    var current=ledger.find(t.id());
                    if(current!=null && current.state().equals("PREPARED") && !debitStarted)ledger.cancelPrepared(t.id());
                    else if(current!=null && current.state().equals("DEBIT_INTENT"))ledger.transition(t.id(),"DEBIT_INTENT","HOLD","individual debit/delivery result unknown; no automatic replay");
                }catch(SQLException dbFailure){healthy=false;e.addSuppressed(dbFailure);}
            }
            throw e;
        }
    }
    /** Old uncertain transactions require manual review. Never replay a debit or inventory mutation. */
    public String claim(String player,String id) throws Exception {
        if(!healthy)throw new IllegalStateException("exchange stopped after ledger error");
        try {
            var t=ledger.find(id);
            if(t==null || !t.player().equals(player) || t.state().equals("DELIVERED") || t.state().equals("CANCELLED"))return "受取可能な取引ではありません。";
            return "未確定の取引です。管理者へ取引番号 "+id+" をお知らせください。自動再出金・再配布は行いません。";
        }catch(SQLException e){healthy=false;throw e;}
    }
}
