package net.domcraft.exchange;

import java.nio.file.*;
import java.sql.*;
import java.time.*;
import java.util.*;

/** Single-server ledger. External wallet/player writes are not a SQL transaction. */
public final class Ledger implements AutoCloseable {
    public record Tx(String id, String player, String product, String revision, long price,
                     byte[] item, int quantity, String day, String state) {}
    private final Connection db;
    private boolean poisoned;
    // Keep legacy metadata tables solely for existing schema-v3 compatibility; never write new receipts.
    private static final Map<String,String> SCHEMA = Map.of(
        "stock", "CREATE TABLE stock(product TEXT PRIMARY KEY, identity TEXT NOT NULL, remaining INTEGER NOT NULL)",
        "tx", "CREATE TABLE tx(id TEXT PRIMARY KEY, nonce TEXT UNIQUE NOT NULL, player TEXT NOT NULL, product TEXT NOT NULL REFERENCES stock(product), revision TEXT NOT NULL, price INTEGER NOT NULL, item BLOB NOT NULL, quantity INTEGER NOT NULL, day TEXT NOT NULL, state TEXT NOT NULL)",
        "tx_player", "CREATE INDEX tx_player ON tx(player,state)",
        "history", "CREATE TABLE history(tx TEXT NOT NULL, state TEXT NOT NULL, time TEXT NOT NULL, detail TEXT NOT NULL)",
        "receipt_metadata", "CREATE TABLE receipt_metadata(tx TEXT PRIMARY KEY REFERENCES tx(id), caller TEXT NOT NULL, kind TEXT NOT NULL, phase TEXT NOT NULL, expected TEXT NOT NULL DEFAULT '', proof TEXT NOT NULL DEFAULT '', acknowledged INTEGER NOT NULL DEFAULT 0, epoch TEXT NOT NULL DEFAULT '', before_hash TEXT NOT NULL DEFAULT '')",
        "wallet_metadata", "CREATE TABLE wallet_metadata(tx TEXT PRIMARY KEY REFERENCES tx(id), player TEXT NOT NULL, caller TEXT NOT NULL, amount INTEGER NOT NULL, currency TEXT NOT NULL, server TEXT NOT NULL, epoch TEXT NOT NULL, provider_sha TEXT NOT NULL, authority_sha TEXT NOT NULL, registry_sha TEXT NOT NULL, phase TEXT NOT NULL, before_balance TEXT NOT NULL DEFAULT '', after_balance TEXT NOT NULL DEFAULT '', commit_sha TEXT NOT NULL DEFAULT '')");
    private static String normalized(String sql) {return sql.replaceAll("\\s+", "").toLowerCase(Locale.ROOT).replace("ifnotexists", "");}
    private static int identify(Connection connection) throws SQLException {
        try (Statement s=connection.createStatement()) {
            try(ResultSet r=s.executeQuery("PRAGMA quick_check")){if(!r.next() || !"ok".equals(r.getString(1)))throw new SQLException("ledger integrity failure");}
            int version;
            try(ResultSet r=s.executeQuery("PRAGMA user_version")){if(!r.next())throw new SQLException("missing version");version=r.getInt(1);}
            if(version<0 || version>3)throw new SQLException("unsupported ledger schema");
            Map<String,String> actual=new HashMap<>();
            try(ResultSet r=s.executeQuery("SELECT name,sql FROM sqlite_schema WHERE name NOT GLOB 'sqlite_*'")){
                while(r.next()){String text=r.getString(2);if(text==null)throw new SQLException("unknown schema object");actual.put(r.getString(1),normalized(text));}
            }
            if(version==0){if(!actual.isEmpty())throw new SQLException("foreign unversioned database");return 0;}
            Map<String,String> expected=new HashMap<>();SCHEMA.forEach((name,sql)->{if((version>=2 || !name.equals("receipt_metadata")) && (version>=3 || !name.equals("wallet_metadata")))expected.put(name,normalized(sql));});
            if(!actual.equals(expected))throw new SQLException("ledger schema ownership mismatch");
            try(ResultSet r=s.executeQuery("PRAGMA foreign_key_check")){if(r.next())throw new SQLException("orphan ledger journal row");}
            try(ResultSet r=s.executeQuery("SELECT 1 FROM stock WHERE remaining < -1 UNION ALL SELECT 1 FROM tx WHERE state NOT IN ('PREPARED','CANCELLED','DEBIT_INTENT','DEBIT_CONFIRMED','DELIVERY_INTENT','DELIVERED','HOLD') OR price<=0 OR quantity<=0 OR length(item)=0 LIMIT 1")){if(r.next())throw new SQLException("invalid ledger row");}
            return version;
        }
    }
    public Ledger(Path path) throws Exception {
        this(path,java.util.function.UnaryOperator.identity());
    }
    Ledger(Path path,java.util.function.UnaryOperator<Connection> decorator) throws Exception {
        Files.createDirectories(path.toAbsolutePath().getParent());
        Class.forName("org.sqlite.JDBC");
        // Inspect existing bytes through a read-only connection before any WAL/DDL/version write.
        if(Files.isSymbolicLink(path))throw new SQLException("symlink ledger refused");
        if(Files.exists(path))try(Connection probe=DriverManager.getConnection("jdbc:sqlite:"+path.toAbsolutePath().toUri()+"?mode=ro")){identify(probe);}
        db = decorator.apply(DriverManager.getConnection("jdbc:sqlite:" + path.toAbsolutePath()));
        try {
          identify(db);
          try (Statement s = db.createStatement()) {
            s.execute("PRAGMA journal_mode=WAL"); s.execute("PRAGMA synchronous=FULL");
            s.execute("PRAGMA busy_timeout=5000"); s.execute("PRAGMA foreign_keys=ON");
          }
          atomic(()->{try(Statement s=db.createStatement()){
              for(String name:List.of("stock","tx","tx_player","history","receipt_metadata","wallet_metadata")){String definition=SCHEMA.get(name);s.execute(definition.replace("CREATE TABLE ","CREATE TABLE IF NOT EXISTS ").replace("CREATE INDEX ","CREATE INDEX IF NOT EXISTS "));}
              s.execute("PRAGMA user_version=3");
          }return null;});
          recover();
        }catch(Exception e){try{db.close();}catch(SQLException closeFailure){e.addSuppressed(closeFailure);}throw e;}
    }
    private PreparedStatement sql(String text, Object... args) throws SQLException {
        usable();
        PreparedStatement p=db.prepareStatement(text);
        for(int i=0;i<args.length;i++) p.setObject(i+1,args[i]);
        return p;
    }
    private int update(String text, Object... args) throws SQLException { try(var p=sql(text,args)){return p.executeUpdate();} }
    private void history(String id,String state,String detail) throws SQLException {
        update("INSERT INTO history VALUES(?,?,?,?)",id,state,Instant.now().toString(),detail);
    }
    private interface Work<T> { T run() throws SQLException; }
    private void usable() throws SQLException {if(poisoned || db.isClosed())throw new SQLException("ledger connection poisoned/closed");}
    private void poison(Throwable original) {
        poisoned=true;
        try{db.close();}catch(Throwable closing){if(closing!=original)original.addSuppressed(closing);}
    }
    private <T> T atomic(Work<T> work) throws SQLException {
        usable();
        try{db.setAutoCommit(false);}catch(SQLException | RuntimeException | Error e){poison(e);throw e;}
        T value;
        try {value=work.run();db.commit();}
        catch(SQLException | RuntimeException | Error e) {
            try{db.rollback();}
            catch(SQLException | RuntimeException | Error rollbackFailure){e.addSuppressed(rollbackFailure);poison(e);throw e;}
            // Restore only after rollback definitely succeeded. No finally implicit commit.
            try{db.setAutoCommit(true);}catch(SQLException | RuntimeException | Error reset){e.addSuppressed(reset);poison(e);}
            throw e;
        }
        try{db.setAutoCommit(true);}catch(SQLException | RuntimeException | Error reset){poison(reset);throw reset;}
        return value;
    }
    private static String identity(Catalog.Product p) { return p.provider()+":"+p.itemId()+":"+p.quantity()+":"+(p.initialStock()<0?"unlimited":"finite"); }
    public synchronized void validateDefinitions(Collection<Catalog.Product> products) throws SQLException {
        for(var p:products)try(var q=sql("SELECT identity FROM stock WHERE product=?",p.id());var r=q.executeQuery()) {
            if(r.next() && !identity(p).equals(r.getString(1)))throw new SQLException("registered product identity cannot change: "+p.id());
        }
    }
    public synchronized void register(Collection<Catalog.Product> products) throws SQLException {
        atomic(() -> {
            for(var p:products) {
                update("INSERT OR IGNORE INTO stock VALUES(?,?,?)",p.id(),identity(p),p.initialStock());
                try(var q=sql("SELECT identity FROM stock WHERE product=?",p.id());var r=q.executeQuery()) {
                    if(!r.next() || !identity(p).equals(r.getString(1))) throw new SQLException("registered product identity cannot change: "+p.id());
                }
            } return null;
        });
    }
    public synchronized long remaining(String product) throws SQLException {
        try(var p=sql("SELECT remaining FROM stock WHERE product=?",product);var r=p.executeQuery()) { if(!r.next()) throw new SQLException("unknown stock"); return r.getLong(1); }
    }
    public synchronized long used(String player,String product,String day) throws SQLException {
        try(var p=sql("SELECT count(*) FROM tx WHERE player=? AND product=? AND day=? AND state<>'CANCELLED'",player,product,day);var r=p.executeQuery()) { r.next();return r.getLong(1); }
    }
    public synchronized boolean blocked(String player) throws SQLException {
        try(var p=sql("SELECT 1 FROM tx WHERE player=? AND state NOT IN ('DELIVERED','CANCELLED') LIMIT 1",player);var r=p.executeQuery()) { return r.next(); }
    }
    public synchronized Tx reserve(String player,String nonce,Catalog catalog,Catalog.Product p,byte[] item,String day) throws SQLException {
        return atomic(() -> {
            if(blocked(player)) throw new SQLException("pending or HOLD transaction exists");
            long stock=remaining(p.id());
            if(stock==0) throw new SQLException("sold out");
            if(p.dailyLimit()>0 && used(player,p.id(),day)>=p.dailyLimit()) throw new SQLException("daily limit");
            String id=UUID.randomUUID().toString();
            update("INSERT INTO tx VALUES(?,?,?,?,?,?,?,?,?,?)",id,nonce,player,p.id(),catalog.revision().toString(),p.price(),item,p.quantity(),day,"PREPARED");
            if(stock>0 && update("UPDATE stock SET remaining=remaining-1 WHERE product=? AND remaining>0",p.id())!=1) throw new SQLException("stock conflict");
            history(id,"PREPARED","reserved");
            return find(id);
        });
    }
    public synchronized void transition(String id,String expected,String state,String detail) throws SQLException {
        atomic(() -> {
            if(update("UPDATE tx SET state=? WHERE id=? AND state=?",state,id,expected)!=1) throw new SQLException("state conflict");
            history(id,state,detail); return null;
        });
    }
    public synchronized void cancelPrepared(String id) throws SQLException {
        atomic(() -> {
            Tx t=find(id);
            if(t==null || !"PREPARED".equals(t.state())) throw new SQLException("cannot cancel after side effect intent");
            if(update("UPDATE tx SET state='CANCELLED' WHERE id=? AND state='PREPARED'",id)!=1) throw new SQLException("state conflict");
            history(id,"CANCELLED","before any external side effect");
            update("UPDATE stock SET remaining=remaining+1 WHERE product=? AND remaining>=0",t.product());return null;
        });
    }
    private static Tx row(ResultSet r) throws SQLException {
        return new Tx(r.getString("id"),r.getString("player"),r.getString("product"),r.getString("revision"),r.getLong("price"),r.getBytes("item"),r.getInt("quantity"),r.getString("day"),r.getString("state"));
    }
    public synchronized Tx find(String id) throws SQLException { try(var p=sql("SELECT * FROM tx WHERE id=?",id);var r=p.executeQuery()){return r.next()?row(r):null;} }
    public synchronized List<Tx> pending(String player) throws SQLException {
        List<Tx> result=new ArrayList<>();
        try(var p=sql("SELECT * FROM tx WHERE player=? AND state NOT IN ('DELIVERED','CANCELLED')",player);var r=p.executeQuery()){while(r.next())result.add(row(r));} return result;
    }
    public synchronized List<Tx> audit() throws SQLException {
        List<Tx> result=new ArrayList<>();
        try(var p=sql("SELECT * FROM tx WHERE state NOT IN ('DELIVERED','CANCELLED') ORDER BY rowid DESC LIMIT 50");var r=p.executeQuery()){while(r.next())result.add(row(r));} return result;
    }
    /** A definite Vault refusal permits releasing the reservation. Never used after an exception. */
    public synchronized void cancelUnpaid(String id) throws SQLException {
        atomic(()->{
            Tx t=find(id);
            if(t==null || !t.state().equals("DEBIT_INTENT"))throw new SQLException("unpaid state conflict");
            if(update("UPDATE tx SET state='CANCELLED' WHERE id=? AND state='DEBIT_INTENT'",id)!=1)throw new SQLException("state conflict");
            history(id,"CANCELLED","Vault refused debit");
            update("UPDATE stock SET remaining=remaining+1 WHERE product=? AND remaining>=0",t.product());return null;
        });
    }
    private synchronized void recover() throws SQLException {
        List<Tx> rows=new ArrayList<>();
        try(var p=sql("SELECT * FROM tx WHERE state IN ('PREPARED','DEBIT_INTENT','DELIVERY_INTENT')");var r=p.executeQuery()){while(r.next())rows.add(row(r));}
        for(Tx t:rows) {
            if(t.state().equals("PREPARED")) {
                boolean attached;
                try(var p=sql("SELECT 1 FROM receipt_metadata WHERE tx=? AND acknowledged=0",t.id());var r=p.executeQuery()){attached=r.next();}
                if(attached)transition(t.id(),"PREPARED","HOLD","restart: MPB prepare uncertain; no replay or automatic release");else cancelPrepared(t.id());
            }
            else transition(t.id(),t.state(),"HOLD","restart: external result unknown, never replay");
        }
    }
    @Override public synchronized void close() throws SQLException {poisoned=true;db.close();}
}
