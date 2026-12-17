package net.domcraft.exchange;

import java.nio.file.*;
import java.util.*;
import java.io.*;
import java.util.zip.GZIPOutputStream;

public final class ExchangeTest {
    static int assertions;
    static void check(boolean value,String text){assertions++;if(!value)throw new AssertionError(text);}
    static Catalog.Product product(String id,long stock,long daily){return new Catalog.Product(id,"test","material","STONE",1,100,"test.use",daily,stock);}
    static Catalog catalog(Catalog.Product p){return new Catalog(UUID.randomUUID(),Map.of(p.id(),p));}
    static class Fake implements ExchangeEngine.Ports {
        boolean permission=true,capacity=true,pay=true,debitResult=true,debitThrow,deliveryThrow,fullAfterDebit;
        int debits,deliveries;
        String persistenceIssue;
        Runnable afterDebit=()->{},afterDelivery=()->{};
        public String persistenceIssue(String player){return persistenceIssue;}
        public boolean permitted(String u,Catalog.Product p){return permission;}
        public boolean canReceive(String u,byte[] item,int quantity){return capacity;}
        public boolean canPay(String u,long price){return pay;}
        public boolean debit(String u,long price){debits++;afterDebit.run();if(debitThrow)throw new IllegalStateException("injected wallet failure");if(fullAfterDebit)capacity=false;return debitResult;}
        public String walletIssue(){return null;}
        public ConfirmedWalletAdapter.Request walletRequest(String u,String tx,long yen){return new ConfirmedWalletAdapter.Request(UUID.fromString(tx),UUID.fromString(u),ConfirmedWalletAdapter.CALLER,yen,"yen",UUID.nameUUIDFromBytes(new byte[]{1}),UUID.nameUUIDFromBytes(new byte[]{2}),"a".repeat(64),"a".repeat(64),"a".repeat(64));}
        public boolean walletCurrent(ConfirmedWalletAdapter.Request r){return true;}
        public ConfirmedWalletAdapter.Proof confirmedDebit(ConfirmedWalletAdapter.Request r){return new ConfirmedWalletAdapter.Proof(debit(r.player().toString(),r.amount())?"CONFIRMED":"REJECTED",r,"1000",Long.toString(1000-r.amount()),"b".repeat(64));}
        public String inventoryEvidence(String u,byte[] item,int q){return "before=abc expected-after=def";}
        public void deliverAndSave(String u,byte[] item,int q){deliveries++;afterDelivery.run();if(deliveryThrow)throw new IllegalStateException("injected after delivery");}
        public ExchangeEngine.DeliveryReceipt deliverAndVerify(String u,String txId,byte[] item,int q){deliverAndSave(u,item,q);return new ExchangeEngine.DeliveryReceipt(true,"fake durable save proof");}
    }
    static class Stack {
        final String meta;final int max;int amount;
        Stack(String meta,int max,int amount){this.meta=meta;this.max=max;this.amount=amount;}
    }
    static final StoragePlanner.Stacks<Stack> STACKS=new StoragePlanner.Stacks<>() {
        public Stack copy(Stack s){return new Stack(s.meta,s.max,s.amount);}
        public boolean empty(Stack s){return s==null;}
        public boolean similar(Stack a,Stack b){return a.meta.equals(b.meta);}
        public int amount(Stack s){return s.amount;}
        public int maximum(Stack s){return s.max;}
        public void amount(Stack s,int n){s.amount=n;}
    };
    static String uid(String name){return UUID.nameUUIDFromBytes(name.getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString();}
    static byte[] item={1,2,3};
    record N(int type,Object value){}
    static N n(int type,Object value){return new N(type,value);}
    static void writeValue(DataOutputStream out,N n) throws IOException {
        switch(n.type()) {
            case 1 -> out.writeByte(((Number)n.value()).intValue());case 2 -> out.writeShort(((Number)n.value()).intValue());
            case 3 -> out.writeInt(((Number)n.value()).intValue());case 4 -> out.writeLong(((Number)n.value()).longValue());
            case 5 -> out.writeFloat(((Number)n.value()).floatValue());case 6 -> out.writeDouble(((Number)n.value()).doubleValue());
            case 8 -> out.writeUTF((String)n.value());
            case 7 -> {byte[] a=(byte[])n.value();out.writeInt(a.length);out.write(a);}
            case 11 -> {int[] a=(int[])n.value();out.writeInt(a.length);for(int v:a)out.writeInt(v);}
            case 12 -> {long[] a=(long[])n.value();out.writeInt(a.length);for(long v:a)out.writeLong(v);}
            case 9 -> {@SuppressWarnings("unchecked") List<N> a=(List<N>)n.value();out.writeByte(a.isEmpty()?0:a.getFirst().type());out.writeInt(a.size());for(N v:a)writeValue(out,v);}
            case 10 -> {@SuppressWarnings("unchecked") Map<String,N> m=(Map<String,N>)n.value();for(var e:m.entrySet()){out.writeByte(e.getValue().type());out.writeUTF(e.getKey());writeValue(out,e.getValue());}out.writeByte(0);}
            default -> { /* deliberate unknown tag fixture */ }
        }
    }
    static byte[] compressed(Map<String,N> root) throws IOException {
        ByteArrayOutputStream bytes=new ByteArrayOutputStream();
        try(DataOutputStream out=new DataOutputStream(new GZIPOutputStream(bytes))){out.writeByte(10);out.writeUTF("");writeValue(out,n(10,root));}return bytes.toByteArray();
    }
    static Map<String,N> stone(int amount) {
        Map<String,N> m=new LinkedHashMap<>();m.put("id",n(8,"minecraft:stone"));m.put("count",n(3,amount));
        m.put("components",n(10,Map.of("minecraft:custom_data",n(10,Map.of("plugin-pdc",n(8,"formal-id"),"bytes",n(7,new byte[]{1,2}),"longs",n(12,new long[]{3,4}))))));return m;
    }
    static N slotted(int slot,int amount) {Map<String,N> m=stone(amount);m.put("Slot",n(1,slot));return n(10,m);}
    static Map<String,N> playerSave(String user,String tx,int amount) {
        UUID id=UUID.fromString(user);Map<String,N> m=new LinkedHashMap<>();
        m.put("DataVersion",n(3,4440));m.put("UUID",n(11,new int[]{(int)(id.getMostSignificantBits()>>32),(int)id.getMostSignificantBits(),(int)(id.getLeastSignificantBits()>>32),(int)id.getLeastSignificantBits()}));
        m.put("BukkitValues",n(10,Map.of("domexchange:delivery_receipt",n(8,tx))));m.put("Inventory",n(9,List.of(slotted(0,amount))));return m;
    }
    static Map<Integer,byte[]> expectedSnapshot(int amount) throws IOException {Map<String,N> m=stone(amount);m.put("DataVersion",n(3,4440));return Map.of(0,compressed(m));}
    static class FixturePorts extends Fake {
        final Path dir;final boolean silentSaveNoop;
        FixturePorts(Path dir,boolean silentSaveNoop){this.dir=dir;this.silentSaveNoop=silentSaveNoop;}
        public ExchangeEngine.DeliveryReceipt deliverAndVerify(String user,String txId,byte[] item,int quantity) {
            // Same memory mutation and void save return in both modes; only durable file differs.
            deliverAndSave(user,item,quantity);
            try {
                if(!silentSaveNoop)Files.write(dir.resolve(user+".dat"),compressed(playerSave(user,txId,2)));
                return SavedInventoryProof.verify(dir,user,txId,4440,expectedSnapshot(2));
            }catch(Exception failure){throw new IllegalStateException(failure);}
        }
    }
    static void invalid(Path file,String body) throws Exception {Files.writeString(file,body);try{Catalog.load(file);throw new AssertionError("accepted invalid catalog");}catch(IllegalArgumentException | org.yaml.snakeyaml.error.YAMLException e){assertions++;}}
    public static void main(String[] args) throws Exception {
        Path root=Path.of(args[0]),tmp=Files.createTempDirectory("exchange-evidence-");
        Stack ordinary=new Stack("same-pdc",64,1);Stack[] full={new Stack("same-pdc",64,60)};
        Stack[] planned=StoragePlanner.plan(full,ordinary,4,64,STACKS);
        check(planned!=null && planned[0].amount==64 && full[0].amount==60,"stack spare capacity and source unchanged");
        check(StoragePlanner.plan(full,ordinary,5,64,STACKS)==null,"full insufficient stack capacity");
        check(StoragePlanner.plan(new Stack[]{new Stack("different-pdc",64,1)},ordinary,1,64,STACKS)==null,"PDC differences cannot stack");
        check(StoragePlanner.plan(new Stack[]{null},new Stack("nonstack",1,1),2,64,STACKS)==null,"nonstack item needs separate slots");
        planned=StoragePlanner.plan(new Stack[]{null,null},new Stack("nonstack",1,1),2,64,STACKS);
        check(planned!=null && planned[0].amount==1 && planned[1].amount==1,"nonstack split");
        planned=StoragePlanner.plan(new Stack[]{null,null},ordinary,65,64,STACKS);
        check(planned!=null && planned[0].amount==64 && planned[1].amount==1,"quantity split");
        check(StoragePlanner.plan(new Stack[]{null},ordinary,17,16,STACKS)==null,"inventory maximum respected");
        check(Catalog.load(root.resolve("src/main/resources/catalog.yml")).products().isEmpty(),"initial empty");
        check(Catalog.load(root.resolve("../config/config/DomExchange/catalog.yml")).products().isEmpty(),"canonical empty");
        check(Catalog.load(root.resolve("docs/catalog.example.yml.disabled")).products().isEmpty(),"example disabled");
        Path y=tmp.resolve("catalog.yml");
        invalid(y,"schema-version: 2\nproducts: {}\n");
        invalid(y,"schema-version: 1\nproducts: {}\nextra: true\n");
        invalid(y,"schema-version: 1\nproducts: {}\nproducts: {}\n");
        String valid="schema-version: 1\nproducts:\n  stone:\n    enabled: true\n    name: Test\n    provider: material\n    item-id: STONE\n    quantity: 1\n    price-yen: 100\n    permission: test.use\n    daily-limit: 1\n    stock-mode: finite\n    initial-stock: 2\n";
        Files.writeString(y,valid);check(Catalog.load(y).products().size()==1,"valid catalog");
        for(String price:List.of("0","-1","1.5","9007199254740992","9223372036854775808","NaN"))invalid(y,valid.replace("price-yen: 100","price-yen: "+price));
        invalid(y,valid.replace("quantity: 1","quantity: 0"));
        invalid(y,valid.replace("    permission: test.use\n",""));
        invalid(y,valid.replace("stock-mode: finite","stock-mode: unlimited"));
        Path db=tmp.resolve("normal.sqlite");Catalog.Product p=product("a",2,1);Catalog c=catalog(p);Fake f=new Fake();
        try(Ledger l=new Ledger(db)) {
            l.register(c.products().values());ExchangeEngine e=new ExchangeEngine(l,f);
            e.buy(uid("u"),"empty",Catalog.empty(),p,item);check(f.debits==0 && f.deliveries==0,"empty catalog no external calls");
            f.permission=false;e.buy(uid("u"),"n0",c,p,item);check(f.debits==0,"no permission no debit");
            f.permission=true;f.capacity=false;e.buy(uid("u"),"n0",c,p,item);check(f.debits==0,"full no debit");
            f.capacity=true;f.pay=false;e.buy(uid("u"),"n0",c,p,item);check(f.debits==0,"insufficient no debit");f.pay=true;
            check(e.buy(uid("u"),"n1",c,p,item).startsWith("交換しました"),"successful purchase");
            e.buy(uid("u"),"n1",c,p,item);check(f.debits==1 && f.deliveries==1,"nonce or daily replay rejected");
            check(l.remaining("a")==1,"stock persisted");
            e.buy(uid("v"),"n2",c,p,item);check(l.remaining("a")==0 && f.debits==2,"last stock");
            e.buy(uid("w"),"n3",c,p,item);check(f.debits==2,"out of stock no debit");
        }
        try(Ledger l=new Ledger(db)) {
            l.register(List.of(product("a",999,1)));check(l.remaining("a")==0,"restart/reload does not refill");
            check(l.used(uid("u"),"a",java.time.LocalDate.now(java.time.ZoneId.of("Asia/Tokyo")).toString())==1,"daily retained");
            check(l.used(uid("u"),"a","2999-01-01")==0,"day isolation");
            var changed=new Catalog.Product("a","test","material","DIAMOND",1,100,"test.use",1,2);
            try{l.register(List.of(changed));throw new AssertionError("identity accepted");}catch(java.sql.SQLException expected){assertions++;}
        }
        Path recover=tmp.resolve("recover.sqlite");String prepared,intent,confirmed,delivery;
        try(Ledger l=new Ledger(recover)) {
            p=product("b",10,-1);c=catalog(p);l.register(List.of(p));
            prepared=l.reserve(uid("prepared"),"r1",c,p,item,"2026-10-09").id();
            intent=l.reserve(uid("intent"),"r2",c,p,item,"2026-10-09").id();l.transition(intent,"PREPARED","DEBIT_INTENT","test");
            confirmed=l.reserve(uid("confirmed"),"r3",c,p,item,"2026-10-09").id();var walletFake=new Fake();var request=walletFake.walletRequest(uid("confirmed"),confirmed,p.price());l.attachWallet(confirmed,request);l.transition(confirmed,"PREPARED","DEBIT_INTENT","test");l.confirmWallet(confirmed,walletFake.confirmedDebit(request),true);
            delivery=l.reserve(uid("delivery"),"r4",c,p,item,"2026-10-09").id();l.transition(delivery,"PREPARED","DEBIT_INTENT","test");l.transition(delivery,"DEBIT_INTENT","DEBIT_CONFIRMED","test");l.transition(delivery,"DEBIT_CONFIRMED","DELIVERY_INTENT","test");
        }
        try(Ledger l=new Ledger(recover)) {
            check(l.find(prepared).state().equals("CANCELLED") && l.remaining("b")==7,"prepared cancelled stock released atomically");
            check(l.find(intent).state().equals("HOLD") && l.blocked(uid("intent")),"debit intent held");
            check(l.find(delivery).state().equals("HOLD") && l.blocked(uid("delivery")),"delivery intent held");
            check(l.find(confirmed).state().equals("DEBIT_CONFIRMED"),"confirmed debit pending after restart");
            f=new Fake();ExchangeEngine e=new ExchangeEngine(l,f);e.claim(uid("confirmed"),confirmed);e.claim(uid("confirmed"),confirmed);
            check(f.debits==0 && f.deliveries==1,"claim no re-debit/re-delivery");
            check(e.claim(uid("intruder"),intent).startsWith("受取可能"),"owner check");
        }
        for(String fault:List.of("wallet-failure","wallet-throw","delivery-throw","full-after-debit")) {
            try(Ledger l=new Ledger(tmp.resolve(fault+".sqlite"))) {
                p=product("f",2,-1);c=catalog(p);l.register(List.of(p));f=new Fake();
                f.debitResult=!fault.equals("wallet-failure");f.debitThrow=fault.equals("wallet-throw");f.deliveryThrow=fault.equals("delivery-throw");f.fullAfterDebit=fault.equals("full-after-debit");
                ExchangeEngine e=new ExchangeEngine(l,f);
                try{e.buy(uid("u"),"unique",c,p,item);}catch(IllegalStateException expected){}
                var t=l.pending(uid("u")).getFirst();
                check(t.state().equals(f.fullAfterDebit?"DEBIT_CONFIRMED":"HOLD"),"fault state: "+fault);
                check(l.remaining("f")==1 && l.blocked(uid("u")),"reservation retained: "+fault);
                if(f.fullAfterDebit){f.capacity=true;e.claim(uid("u"),t.id());check(f.debits==1 && f.deliveries==1,"full claim only once");}
            }
        }
        try(Ledger l=new Ledger(tmp.resolve("nonce.sqlite"))) {
            p=product("n",4,-1);c=catalog(p);l.register(List.of(p));f=new Fake();ExchangeEngine e=new ExchangeEngine(l,f);
            e.buy(uid("u"),"same",c,p,item);e.buy(uid("u"),"same",c,p,item);check(f.debits==1 && l.remaining("n")==3,"global unique nonce persists");
        }
        Path closed=tmp.resolve("closed.sqlite");Ledger l=new Ledger(closed);p=product("z",2,-1);c=catalog(p);l.register(List.of(p));l.close();f=new Fake();ExchangeEngine e=new ExchangeEngine(l,f);
        try{e.buy(uid("u"),"closed",c,p,item);}catch(Exception expected){}
        check(!e.healthy() && f.debits==0,"DB error stops before debit");
        for(String phase:List.of("debit","delivery")) {
            Path faultDb=tmp.resolve("db-after-"+phase+".sqlite");Ledger faultLedger=new Ledger(faultDb);
            p=product("db",2,-1);c=catalog(p);faultLedger.register(List.of(p));f=new Fake();
            Runnable close=()->{try{faultLedger.close();}catch(Exception failure){throw new RuntimeException(failure);}};
            if(phase.equals("debit"))f.afterDebit=close;else f.afterDelivery=close;
            e=new ExchangeEngine(faultLedger,f);try{e.buy(uid("u"),"fault",c,p,item);}catch(Exception expected){}
            check(!e.healthy(),"DB commit failure disables: "+phase);
            try(Ledger restored=new Ledger(faultDb)) {
                check(restored.pending(uid("u")).getFirst().state().equals("HOLD"),"DB result failure held on restart: "+phase);
                Fake newPorts=new Fake();ExchangeEngine restoredEngine=new ExchangeEngine(restored,newPorts);
                restoredEngine.buy(uid("u"),"replay",c,p,item);restoredEngine.claim(uid("u"),restored.pending(uid("u")).getFirst().id());
                check(newPorts.debits==0 && newPorts.deliveries==0,"DB failure never replayed: "+phase);
            }
        }
        Path version=tmp.resolve("future.sqlite");try(Ledger ignored=new Ledger(version)){}
        try(var conn=java.sql.DriverManager.getConnection("jdbc:sqlite:"+version);var s=conn.createStatement()){s.execute("PRAGMA user_version=4");}
        try(Ledger ignored=new Ledger(version)){throw new AssertionError("future schema accepted");}catch(java.sql.SQLException expected){assertions++;}
        try(Ledger competition=new Ledger(tmp.resolve("competition.sqlite"))) {
            var prod=product("last",1,-1);var cat=catalog(prod);competition.register(List.of(prod));
            Fake ports=new Fake();var competingEngine=new ExchangeEngine(competition,ports);
            var start=new java.util.concurrent.CountDownLatch(1);List<Throwable> failures=Collections.synchronizedList(new ArrayList<>());
            Runnable attempt=()->{try{start.await();String user=uid(Thread.currentThread().getName());competingEngine.buy(user,user,cat,prod,item);}catch(Throwable failure){failures.add(failure);}};
            Thread a=new Thread(attempt,"a"),b=new Thread(attempt,"b");a.start();b.start();start.countDown();a.join();b.join();
            check(failures.isEmpty() && ports.debits==1 && ports.deliveries==1 && competition.remaining("last")==0,"concurrent last stock only one buyer");
        }
        String user=UUID.randomUUID().toString(),txId=UUID.randomUUID().toString();Path proofDir=tmp.resolve("playerdata");Files.createDirectories(proofDir);Path save=proofDir.resolve(user+".dat");
        Map<String,N> good=playerSave(user,txId,2);Files.write(save,compressed(good));
        byte[] beforeProof=Files.readAllBytes(save);
        check(SavedInventoryProof.verify(proofDir,user,txId,4440,expectedSnapshot(2)).verified(),"canonical save marker UUID version and PDC item proof");
        check(Arrays.equals(beforeProof,Files.readAllBytes(save)),"proof never rewrites player data");
        check(!SavedInventoryProof.verify(proofDir,user,UUID.randomUUID().toString(),4440,expectedSnapshot(2)).verified(),"old marker cannot prove current transaction");
        check(!SavedInventoryProof.verify(proofDir,user,txId,4441,expectedSnapshot(2)).verified(),"current data version mismatch");
        check(!SavedInventoryProof.verify(proofDir,user,txId,4440,expectedSnapshot(3)).verified(),"marker alone cannot prove inventory");
        var changedComponents=stone(2);changedComponents.put("DataVersion",n(3,4440));changedComponents.put("components",n(10,Map.of("minecraft:custom_data",n(10,Map.of("plugin-pdc",n(8,"other-id"))))));
        check(!SavedInventoryProof.verify(proofDir,user,txId,4440,Map.of(0,compressed(changedComponents))).verified(),"all components/PDC compared");
        var missingSlot=new HashMap<>(good);missingSlot.put("Inventory",n(9,List.of()));Files.write(save,compressed(missingSlot));
        check(!SavedInventoryProof.verify(proofDir,user,txId,4440,expectedSnapshot(2)).verified(),"missing expected storage rejected");
        for(List<N> slots:List.of(List.of(slotted(0,2),slotted(0,2)),List.of(slotted(0,2),slotted(36,1)),List.of(slotted(0,2),slotted(99,1)))) {
            var bad=new HashMap<>(good);bad.put("Inventory",n(9,slots));Files.write(save,compressed(bad));
            check(!SavedInventoryProof.verify(proofDir,user,txId,4440,expectedSnapshot(2)).verified(),"duplicate or unsupported storage Slot rejected");
        }
        var equipment=new HashMap<>(good);equipment.put("Inventory",n(9,List.of(slotted(0,2),slotted(100,1),slotted(150,1))));Files.write(save,compressed(equipment));
        check(SavedInventoryProof.verify(proofDir,user,txId,4440,expectedSnapshot(2)).verified(),"armor/offhand not used as storage proof");
        var wrongUuid=playerSave(UUID.randomUUID().toString(),txId,2);Files.write(save,compressed(wrongUuid));
        check(!SavedInventoryProof.verify(proofDir,user,txId,4440,expectedSnapshot(2)).verified(),"saved UUID identity verified");
        var oldVersion=new HashMap<>(good);oldVersion.put("DataVersion",n(3,4439));Files.write(save,compressed(oldVersion));
        check(!SavedInventoryProof.verify(proofDir,user,txId,4440,expectedSnapshot(2)).verified(),"old save data version rejected");
        var unknown=new HashMap<>(good);unknown.put("unknown",n(13,null));Files.write(save,compressed(unknown));
        check(!SavedInventoryProof.verify(proofDir,user,txId,4440,expectedSnapshot(2)).verified(),"unknown NBT tag rejected");
        byte[] normal=compressed(good);Files.write(save,Arrays.copyOf(normal,normal.length-5));
        check(!SavedInventoryProof.verify(proofDir,user,txId,4440,expectedSnapshot(2)).verified(),"truncated gzip rejected");
        Files.write(save,new byte[SavedInventoryProof.MAX_COMPRESSED+1]);
        check(!SavedInventoryProof.verify(proofDir,user,txId,4440,expectedSnapshot(2)).verified(),"compressed size bounded");
        Map<String,N> deep=Map.of("leaf",n(8,"x"));for(int i=0;i<70;i++)deep=Map.of("child",n(10,deep));
        var depthRoot=new HashMap<>(good);depthRoot.put("deep",n(10,deep));Files.write(save,compressed(depthRoot));
        check(!SavedInventoryProof.verify(proofDir,user,txId,4440,expectedSnapshot(2)).verified(),"NBT depth bounded");
        var expanded=new LinkedHashMap<>(good);String large="x".repeat(65500);for(int i=0;i<300;i++)expanded.put("field"+i,n(8,large));Files.write(save,compressed(expanded));
        check(!SavedInventoryProof.verify(proofDir,user,txId,4440,expectedSnapshot(2)).verified(),"expanded gzip size bounded");
        ByteArrayOutputStream collectionBytes=new ByteArrayOutputStream();
        try(DataOutputStream out=new DataOutputStream(new GZIPOutputStream(collectionBytes))){out.writeByte(10);out.writeUTF("");out.writeByte(9);out.writeUTF("oversized");out.writeByte(10);out.writeInt(SavedInventoryProof.MAX_COLLECTION+1);out.writeByte(0);}
        Files.write(save,collectionBytes.toByteArray());check(!SavedInventoryProof.verify(proofDir,user,txId,4440,expectedSnapshot(2)).verified(),"NBT collection length bounded");
        for(boolean silent:List.of(true,false)) {
            String buyer=UUID.randomUUID().toString();Files.write(proofDir.resolve(buyer+".dat"),compressed(playerSave(buyer,UUID.randomUUID().toString(),1)));
            Path transactionDb=tmp.resolve(silent?"silent-save-failure.sqlite":"verified-save.sqlite");
            try(Ledger transactions=new Ledger(transactionDb)) {
                var prod=product("save",2,-1);var cat=catalog(prod);transactions.register(List.of(prod));FixturePorts ports=new FixturePorts(proofDir,silent);var transactionEngine=new ExchangeEngine(transactions,ports);
                String outcome=transactionEngine.buy(buyer,"proof-nonce",cat,prod,item);
                check(ports.debits==1 && ports.deliveries==1,"same normal void-save return and memory delivery: "+silent);
                if(silent) {
                    check(transactions.pending(buyer).getFirst().state().equals("HOLD") && !transactionEngine.healthy() && outcome.contains("保存結果"),"silent save failure visibly HOLD and stop, never DELIVERED");
                    check(transactions.remaining("save")==1 && transactions.blocked(buyer),"silent failure reservation remains");
                }else check(transactions.pending(buyer).isEmpty() && transactionEngine.healthy() && outcome.startsWith("交換しました"),"verified actual save completes");
            }
            if(silent)try(Ledger restored=new Ledger(transactionDb)) {
                Fake ports=new Fake();ExchangeEngine recoveredEngine=new ExchangeEngine(restored,ports);String id=restored.pending(buyer).getFirst().id();recoveredEngine.claim(buyer,id);
                var prod=product("save",2,-1);recoveredEngine.buy(buyer,"try-again",catalog(prod),prod,item);
                check(restored.find(id).state().equals("HOLD") && ports.debits==0 && ports.deliveries==0,"silent failure remains held on restart, no redebit/redelivery");
            }
        }
        try(Ledger legacy=new Ledger(tmp.resolve("legacy-void-save.sqlite"))) {
            var prod=product("legacy",2,-1);var cat=catalog(prod);legacy.register(List.of(prod));Fake delegate=new Fake();
            ExchangeEngine.Ports legacyPorts=new ExchangeEngine.Ports() {
                public boolean permitted(String u,Catalog.Product p){return true;}
                public boolean canReceive(String u,byte[] bytes,int q){return true;}
                public boolean canPay(String u,long yen){return true;}
                public boolean debit(String u,long yen){return delegate.debit(u,yen);}
                public String inventoryEvidence(String u,byte[] bytes,int q){return "legacy";}
                public void deliverAndSave(String u,byte[] bytes,int q){delegate.deliverAndSave(u,bytes,q);}
            };
            var legacyEngine=new ExchangeEngine(legacy,legacyPorts);legacyEngine.buy(uid("legacy-buyer"),"legacy-nonce",cat,prod,item);
            check(legacy.pending(uid("legacy-buyer")).isEmpty() && legacyEngine.healthy() && delegate.debits==0 && delegate.deliveries==0,"legacy wallet unavailable rejects before side effects");
        }
        try(Ledger syncing=new Ledger(tmp.resolve("sync-unproven.sqlite"))) {
            var prod=product("sync",2,-1);var cat=catalog(prod);syncing.register(List.of(prod));Fake ports=new Fake();ports.persistenceIssue="SYNC_UNPROVEN: MySqlPlayerBridge";var syncingEngine=new ExchangeEngine(syncing,ports);
            String outcome=syncingEngine.buy(uid("sync-player"),"sync-before",cat,prod,item);
            check(outcome.contains("SYNC_UNPROVEN") && ports.debits==0 && ports.deliveries==0 && syncing.remaining("sync")==2,"MPB unproven authority rejected before any debit/reservation/delivery");
            ports.persistenceIssue=null;ports.fullAfterDebit=true;syncingEngine.buy(uid("paid-pending"),"sync-pending",cat,prod,item);
            var paid=syncing.pending(uid("paid-pending")).getFirst();ports.capacity=true;ports.persistenceIssue="SYNC_UNPROVEN: MySqlPlayerBridge";
            syncingEngine.claim(uid("paid-pending"),paid.id());check(syncing.find(paid.id()).state().equals("DEBIT_CONFIRMED") && ports.deliveries==0,"sync unproven before claim keeps paid pending with no delivery");
        }
        try(Ledger syncing=new Ledger(tmp.resolve("sync-became-unproven.sqlite"))) {
            var prod=product("sync-late",2,-1);var cat=catalog(prod);syncing.register(List.of(prod));Fake ports=new Fake() {
                public ExchangeEngine.DeliveryReceipt deliverAndVerify(String u,String tx,byte[] bytes,int q) {
                    deliverAndSave(u,bytes,q);return new ExchangeEngine.DeliveryReceipt(false,"SYNC_UNPROVEN: authority changed after delivery");
                }
            };
            var syncingEngine=new ExchangeEngine(syncing,ports);syncingEngine.buy(uid("sync-late-player"),"sync-late",cat,prod,item);
            check(syncing.pending(uid("sync-late-player")).getFirst().state().equals("HOLD") && !syncingEngine.healthy() && ports.debits==1 && ports.deliveries==1,"late sync uncertainty after actual delivery held, never DELIVERED");
        }
        System.out.println("PASS "+assertions+" assertions; evidence databases: "+tmp);
    }
}
