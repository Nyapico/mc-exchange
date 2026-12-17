package net.domcraft.exchange;
import java.nio.file.*;import java.time.*;import java.util.*;import java.util.concurrent.*;
public final class ReceiptF1CallerTest {
 static final String A="a".repeat(64), B="b".repeat(64); static final UUID E=UUID.randomUUID();
 static void check(boolean ok,String msg){if(!ok)throw new AssertionError(msg);}
 static Catalog.Product product(){return new Catalog.Product("test","test","test","test",1,1000,"test",0,10);}
 static final class Ports implements ReceiptExchange.Ports {
  Map<String,ReceiptExchange.Proof> receipts=new HashMap<>();Map<String,String> status=new HashMap<>();List<String> calls=new ArrayList<>();int debits,applies,acks,aborts;long balance=5000;boolean unavailable,debitFailure,paidUnknown;
  public String issue(String p){return null;}public String walletIssue(){return null;}public boolean permitted(String p,Catalog.Product x){return true;}public boolean revisionCurrent(UUID r){return true;}public boolean canReceive(String p,byte[] i,int q){return true;}public boolean canPay(String p,long y){return true;}public boolean ready(String p,Object l){return true;}
  public boolean debit(String p,long y){calls.add("debit");debits++;if(debitFailure || balance<y)return false;balance-=y;return true;}
  public String recordPaid(String p,Object lease){calls.add("paid");check(calls.get(calls.size()-2).equals("debit"),"Vault/PAID consecutive on same server-thread callback");if(paidUnknown)return "UNKNOWN";status.put(lease.toString(),"PAID");return "PAID";}
  public CompletionStage<ReceiptExchange.Preparation> prepare(String p,String tx){throw new AssertionError("legacy");}
  public CompletionStage<ReceiptExchange.Preparation> preparePaid(String p,String tx,ReceiptExchange.Snapshot plan,long amount){check(plan.fingerprint().equals(B)&&amount==1000,"durable plan/amount before READY");return CompletableFuture.completedFuture(new ReceiptExchange.Preparation("READY",tx,E.toString(),A,""));}
  public CompletionStage<String> abort(String p,Object l){aborts++;status.put(l.toString(),"ABORTED");return CompletableFuture.completedFuture("ABORTED");}
  public ReceiptExchange.Snapshot plan(String p,byte[] i,int q){return new ReceiptExchange.Snapshot(i,B);}public void apply(String p,ReceiptExchange.Snapshot s){applies++;}
  ReceiptExchange.Proof committed(String p,String tx){return new ReceiptExchange.Proof("COMMITTED",p,tx,ReceiptExchange.CALLER,E.toString(),A,B,"");}
  public CompletionStage<ReceiptExchange.Proof> commit(String p,String tx,Object l,ReceiptExchange.Snapshot s){var proof=committed(p,tx);receipts.put(tx,proof);return CompletableFuture.completedFuture(unavailable?new ReceiptExchange.Proof("UNKNOWN","","","","","","",""):proof);}
  public CompletionStage<ReceiptExchange.Proof> query(String p,String tx){return CompletableFuture.completedFuture(receipts.getOrDefault(tx,new ReceiptExchange.Proof("ABORTED","","","","","","","ABORTED")));}
  public CompletionStage<String> acknowledge(String p,String tx){acks++;return CompletableFuture.completedFuture("ACKNOWLEDGED");}public void onMain(Runnable r){calls.add("main");r.run();}
 }
 public static void main(String[] args)throws Exception {
  Catalog.Product product=product();Catalog c=new Catalog(UUID.randomUUID(),Map.of(product.id(),product));Path dir=Files.createTempDirectory("receipt-f1-caller-");String player=UUID.randomUUID().toString();Ports ports=new Ports();String tx;
  try(Ledger l=new Ledger(dir.resolve("paid.db"))){l.register(List.of(product));ports.unavailable=true;ReceiptExchange e=new ReceiptExchange(l,ports);e.buy(player,UUID.randomUUID().toString(),c,product,new byte[]{1}).toCompletableFuture().get();tx=l.pending(player).get(0).id();check(!e.healthy(),"MPB shared DB UNKNOWN stops all exchange");e.buy(UUID.randomUUID().toString(),UUID.randomUUID().toString(),c,product,new byte[]{1}).toCompletableFuture().get();check(ports.debits==1&&ports.applies==1,"global stop admits no additional debit");}
  try(Ledger l=new Ledger(dir.resolve("paid.db"))){ReceiptExchange e=new ReceiptExchange(l,ports);int debits=ports.debits,applies=ports.applies;e.recover();e.recover();check(l.find(tx).state().equals("DELIVERED")&&!l.blocked(player),"offline restart finalizes caller");check(ports.debits==debits&&ports.applies==applies&&ports.acks==1,"recovery no duplicate debit/apply/ACK");}
  Ports failed=new Ports();failed.debitFailure=true;
  try(Ledger l=new Ledger(dir.resolve("failed.db"))){l.register(List.of(product));ReceiptExchange e=new ReceiptExchange(l,failed);e.buy(player,UUID.randomUUID().toString(),c,product,new byte[]{1}).toCompletableFuture().get();check(failed.aborts==1&&!failed.calls.contains("paid")&&failed.applies==0,"withdraw failure abortUnmutated without PAID or item");check(!l.blocked(player)&&l.remaining(product.id())==10,"failed withdrawal releases barrier and stock once");}
  Ports unknown=new Ports();unknown.paidUnknown=true;
  try(Ledger l=new Ledger(dir.resolve("unknown.db"))){l.register(List.of(product));ReceiptExchange e=new ReceiptExchange(l,unknown);e.buy(player,UUID.randomUUID().toString(),c,product,new byte[]{1}).toCompletableFuture().get();check(!e.healthy()&&unknown.balance==4000&&unknown.applies==0,"PAID UNKNOWN keeps paid amount and stops all, no refund/replay");}
  for(String mpb:List.of("ABORTED","NOT_COMMITTED")){
   String p=UUID.randomUUID().toString();String id;Path db=dir.resolve(mpb+".db");Ports cancelled=new Ports();
   try(Ledger l=new Ledger(db)){l.register(List.of(product));id=l.reserve(p,UUID.randomUUID().toString(),c,product,new byte[]{1},LocalDate.now().toString()).id();l.attachReceipt(id,ReceiptExchange.CALLER);l.receiptPhase(id,"PREPARING",B,"");cancelled.receipts.put(id,new ReceiptExchange.Proof(mpb,"","","","","","","missing"));}
   try(Ledger l=new Ledger(db)){ReceiptExchange e=new ReceiptExchange(l,cancelled);e.recover();e.recover();check(l.find(id).state().equals("CANCELLED"),"MPB cancellation converges "+mpb);check(l.remaining(product.id())==10,"stock restored once "+mpb);check(cancelled.debits==0&&cancelled.applies==0,"cancel has no side effects");}
  }
  try(Ledger l=new Ledger(dir.resolve("prepared.db"))){l.register(List.of(product));String p=UUID.randomUUID().toString(),id=l.reserve(p,UUID.randomUUID().toString(),c,product,new byte[]{1},LocalDate.now().toString()).id();l.attachReceipt(id,ReceiptExchange.CALLER);l.receiptPhase(id,"PREPARING",B,"");Ports waiting=new Ports();waiting.receipts.put(id,new ReceiptExchange.Proof("NOT_COMMITTED","","","","","","","PREPARED"));ReceiptExchange e=new ReceiptExchange(l,waiting);e.recover();check(l.blocked(p)&&!l.find(id).state().equals("CANCELLED")&&waiting.acks==0,"PREPARED retains journal and reservation; must not falsely cancel live PAID lease");}
  System.out.println("PASS memory Vault same-tick debit/PAID, offline MPB-only ACK, shared DB global stop, failed debit abort, PAID UNKNOWN no replay/refund, no duplicate debit/apply/stock restore");
 }
}
