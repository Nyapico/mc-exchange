package net.domcraft.exchange;

import java.util.*;
import java.nio.file.*;
import org.bukkit.*;
import org.bukkit.command.*;
import org.bukkit.entity.Player;
import org.bukkit.event.*;
import org.bukkit.event.inventory.*;
import org.bukkit.inventory.*;
import org.bukkit.plugin.java.JavaPlugin;
import net.milkbowl.vault.economy.*;

public final class DomExchangePlugin extends JavaPlugin implements Listener {
    private Catalog catalog=Catalog.empty();
    private Map<String,byte[]> items=Map.of();
    private final Map<String,ItemResolver> resolvers=new HashMap<>();
    private Ledger ledger;
    private ExchangeEngine engine;
    private boolean hub;
    /** Main-thread registration only. Provider names are explicit catalog identifiers. */
    public void registerResolver(String provider,ItemResolver resolver) {
        if(!Bukkit.isPrimaryThread()) throw new IllegalStateException("main thread required");
        if(provider.equals("material") || !provider.matches("[a-z0-9_-]+") || resolvers.containsKey(provider)) throw new IllegalArgumentException("duplicate or reserved provider");
        resolvers.put(provider,Objects.requireNonNull(resolver));
    }
    @Override public void onEnable() {
        saveDefaultConfig();
        if(!Files.exists(getDataFolder().toPath().resolve("catalog.yml"))) saveResource("catalog.yml",false);
        hub="hub".equals(getConfig().getString("server-role","disabled"));
        if(!hub) {getLogger().warning("server-role is not hub; purchasing disabled");return;}
        try {
            ledger=new Ledger(getDataFolder().toPath().resolve("data/transactions.sqlite"));
            engine=new ExchangeEngine(ledger,new PaperPorts());
            try {install(loadCandidate());} catch(Exception e){getLogger().warning("Invalid initial catalog: purchasing remains empty ("+e.getClass().getSimpleName()+")");}
            getServer().getPluginManager().registerEvents(this,this);
        }catch(Exception e){getLogger().severe("Ledger unavailable; exchange disabled ("+e.getClass().getSimpleName()+")");hub=false;}
    }
    @Override public void onDisable() {
        for(Player p:Bukkit.getOnlinePlayers()) if(p.getOpenInventory().getTopInventory().getHolder() instanceof Menu) p.closeInventory();
        if(ledger!=null)try{ledger.close();}catch(Exception e){getLogger().severe("Ledger close failed");}
    }
    private record Candidate(Catalog catalog,Map<String,byte[]> items){}
    private Candidate loadCandidate() throws Exception {
        Catalog next=Catalog.load(getDataFolder().toPath().resolve("catalog.yml"));
        Map<String,byte[]> resolved=new LinkedHashMap<>();
        for(var p:next.products().values()) {
            ItemStack item;
            if(p.provider().equals("material")) {
                Material material=Material.matchMaterial(p.itemId());
                if(material==null || !material.isItem() || material.isAir()) throw new IllegalArgumentException("invalid Material: "+p.id());
                item=new ItemStack(material);
            }else {
                ItemResolver resolver=resolvers.get(p.provider());
                if(resolver==null) throw new IllegalArgumentException("unregistered custom provider: "+p.provider());
                item=resolver.resolve(p.itemId());
            }
            if(item==null || item.getType().isAir() || !item.getType().isItem()) throw new IllegalArgumentException("unknown item: "+p.id());
            item=item.clone();item.setAmount(1);resolved.put(p.id(),item.serializeAsBytes());
        }
        ledger.validateDefinitions(next.products().values());
        return new Candidate(next,Collections.unmodifiableMap(resolved));
    }
    private void install(Candidate c) throws Exception {
        ledger.register(c.catalog.products().values());
        catalog=c.catalog;items=c.items;
        for(Player p:Bukkit.getOnlinePlayers()) if(p.getOpenInventory().getTopInventory().getHolder() instanceof Menu) p.closeInventory();
    }
    @Override public boolean onCommand(CommandSender sender,Command command,String label,String[] args) {
        if(!hub || engine==null){sender.sendMessage("交換所はこのサーバーでは停止中です。");return true;}
        try {
            if(command.getName().equalsIgnoreCase("exchangeadmin")) {
                String sub=args.length==0?"":args[0].toLowerCase(Locale.ROOT);
                if(!Set.of("validate","preview","reload","audit").contains(sub)){sender.sendMessage("/exchangeadmin validate|preview|reload|audit");return true;}
                if(!sender.hasPermission("domexchange.admin."+sub)){sender.sendMessage("権限がありません。");return true;}
                if(sub.equals("audit")){for(var t:ledger.audit())sender.sendMessage(t.id()+" "+t.player()+" "+t.product()+" "+t.state());return true;}
                Candidate c=loadCandidate();
                if(sub.equals("reload"))install(c);
                sender.sendMessage("カタログ検証OK: 有効商品 "+c.catalog.products().size()+"件"+(sub.equals("reload")?"、反映しました。":"、稼働設定は変更していません。"));
                if(sub.equals("preview"))for(var p:c.catalog.products().values())sender.sendMessage(p.id()+" / "+p.name()+" / "+p.quantity()+"個 / "+p.price()+"円 / 日次="+(p.dailyLimit()<0?"無制限":p.dailyLimit()));
                return true;
            }
            if(!(sender instanceof Player player)){sender.sendMessage("プレイヤー専用です。");return true;}
            if(!player.hasPermission("domexchange.use")){player.sendMessage("権限がありません。");return true;}
            if(joinSyncLocked(player)){player.sendMessage("参加時のデータ同期中です。少し待ってください。");return true;}
            if(args.length==1 && args[0].equalsIgnoreCase("claim")) {
                for(var t:ledger.pending(player.getUniqueId().toString()))player.sendMessage(engine.claim(t.player(),t.id()));
                return true;
            }
            if(!healthy()){player.sendMessage("障害のため交換所は停止中です。管理者へお問い合わせください。");return true;}
            open(player,null);return true;
        }catch(Exception e){sender.sendMessage("検証または取引を停止しました。既存設定を保持し、不明な取引は再実行しません。");getLogger().warning("Exchange operation failed: "+e.getClass().getSimpleName());return true;}
    }
    private static final class Menu implements InventoryHolder {
        final UUID owner,revision,nonce=UUID.randomUUID(); final String confirm;
        final Map<Integer,String> products=new HashMap<>(); Inventory inventory; boolean consumed;
        Menu(UUID owner,UUID revision,String confirm){this.owner=owner;this.revision=revision;this.confirm=confirm;}
        public Inventory getInventory(){return inventory;}
    }
    private boolean healthy(){return engine.healthy();}
    private boolean joinSyncLocked(Player player) {
        var mpb=getServer().getPluginManager().getPlugin("MySqlPlayerBridge");
        if(mpb==null)return false;
        if(!mpb.isEnabled())return true;
        try {
            Object handler=mpb.getClass().getField("mySqlConnectionHandler").get(null);
            Object manager=handler.getClass().getMethod("getMySqlDataManager").invoke(handler);
            return !Boolean.FALSE.equals(manager.getClass().getMethod("isJoinSyncLocked",UUID.class).invoke(manager,player.getUniqueId()));
        }catch(ReflectiveOperationException | RuntimeException e){return true;}
    }
    private ItemStack icon(Material material,String name,List<String> lore) {
        ItemStack item=new ItemStack(material);var meta=item.getItemMeta();meta.setDisplayName(name);meta.setLore(lore);item.setItemMeta(meta);return item;
    }
    private void open(Player player,String confirm) throws Exception {
        Menu menu=new Menu(player.getUniqueId(),catalog.revision(),confirm);
        menu.inventory=Bukkit.createInventory(menu,confirm==null?54:27,confirm==null?"交換所":"交換の確認");
        if(confirm==null) {
            if(catalog.products().isEmpty())menu.inventory.setItem(22,icon(Material.PAPER,"現在、交換できる商品はありません",List.of("商品が登録されるまでお待ちください。")));
            int slot=0;
            for(var p:catalog.products().values()) {
                ItemStack item=ItemStack.deserializeBytes(items.get(p.id()));var meta=item.getItemMeta();meta.setDisplayName(p.name());
                long used=ledger.used(player.getUniqueId().toString(),p.id(),java.time.LocalDate.now(java.time.ZoneId.of("Asia/Tokyo")).toString());
                long remaining=ledger.remaining(p.id());
                meta.setLore(List.of("1セット: "+p.quantity()+"個","価格: "+p.price()+"円","本日の残り: "+(p.dailyLimit()<0?"無制限":Math.max(0,p.dailyLimit()-used)),"在庫: "+(remaining<0?"無制限":remaining),"クリックで確認"));item.setItemMeta(meta);
                menu.inventory.setItem(slot,item);menu.products.put(slot++,p.id());
            }
        }else {
            var p=catalog.products().get(confirm);if(p==null)return;
            menu.inventory.setItem(13,icon(Material.LIME_WOOL,"1セット交換する",List.of(p.name(),p.quantity()+"個 / "+p.price()+"円","左クリックで確定")));
            menu.inventory.setItem(22,icon(Material.RED_WOOL,"キャンセル",List.of()));
        }
        player.openInventory(menu.inventory);
    }
    @EventHandler(priority=EventPriority.HIGHEST)
    public void click(InventoryClickEvent event) {
        if(!(event.getView().getTopInventory().getHolder() instanceof Menu menu))return;
        event.setCancelled(true);
        if(!(event.getWhoClicked() instanceof Player player) || joinSyncLocked(player) || !menu.owner.equals(player.getUniqueId()) ||
           !menu.revision.equals(catalog.revision()) || menu.consumed || event.getClick()!=ClickType.LEFT ||
           event.getRawSlot()<0 || event.getRawSlot()>=menu.inventory.getSize())return;
        if(menu.confirm==null) {
            String product=menu.products.get(event.getRawSlot());if(product==null)return;
            menu.consumed=true;
            Bukkit.getScheduler().runTask(this,()->{try{if(menu.revision.equals(catalog.revision()))open(player,product);}catch(Exception e){player.sendMessage("交換画面を開けませんでした。");}});
        }else if(event.getRawSlot()==13) {
            menu.consumed=true;
            Bukkit.getScheduler().runTask(this,()->{
                player.closeInventory();
                if(!menu.revision.equals(catalog.revision()) || !healthy())return;
                var p=catalog.products().get(menu.confirm);if(p==null)return;
                try{
                    player.sendMessage(engine.buy(player.getUniqueId().toString(),menu.nonce.toString(),catalog,p,items.get(p.id())));
                }
                catch(Exception e){player.sendMessage("処理を停止しました。取引を再実行せず管理者へお問い合わせください。");getLogger().severe("Transaction stopped: "+e.getClass().getSimpleName());}
            });
        }else if(event.getRawSlot()==22){menu.consumed=true;Bukkit.getScheduler().runTask(this,()->player.closeInventory());}
    }
    @EventHandler(priority=EventPriority.HIGHEST)
    public void drag(InventoryDragEvent event){if(event.getView().getTopInventory().getHolder() instanceof Menu)event.setCancelled(true);}
    private interface WalletBridge {
        boolean available();
        boolean has(Player player,long yen);
        boolean debit(Player player,long yen);
    }
    // Loaded only after Vault is confirmed enabled; empty catalog works without Vault classes.
    private static final class VaultWalletBridge implements WalletBridge {
        private final Economy economy;
        private VaultWalletBridge(Economy economy){this.economy=economy;}
        static WalletBridge connect(Server server) {
            var service=server.getServicesManager().getRegistration(Economy.class);
            return service==null?null:new VaultWalletBridge(service.getProvider());
        }
        public boolean available(){return economy.isEnabled();}
        public boolean has(Player player,long yen){return economy.has(player,(double)yen);}
        public boolean debit(Player player,long yen){
            return economy.withdrawPlayer(player,(double)yen).transactionSuccess();
        }
    }
    private WalletBridge wallet() {
        if(!getServer().getPluginManager().isPluginEnabled("Vault"))return null;
        return VaultWalletBridge.connect(getServer());
    }
    private Player player(String id){return Bukkit.getPlayer(UUID.fromString(id));}
    /** Builds the full storage mutation before applying it. Never drops leftover items. */
    static ItemStack[] planned(Player player,byte[] bytes,int quantity) {
        if(player==null || !player.isOnline() || player.isDead())return null;
        ItemStack item=ItemStack.deserializeBytes(bytes);item.setAmount(1);
        return StoragePlanner.plan(player.getInventory().getStorageContents(),item,quantity,player.getInventory().getMaxStackSize(),STACKS);
    }
    private static final StoragePlanner.Stacks<ItemStack> STACKS=new StoragePlanner.Stacks<>() {
        public ItemStack copy(ItemStack value){return value.clone();}
        public boolean empty(ItemStack value){return value==null || value.getType().isAir();}
        public boolean similar(ItemStack a,ItemStack b){return a.isSimilar(b);}
        public int amount(ItemStack value){return value.getAmount();}
        public int maximum(ItemStack value){return value.getMaxStackSize();}
        public void amount(ItemStack value,int n){value.setAmount(n);}
    };
    private final class PaperPorts implements ExchangeEngine.Ports {
        public String persistenceIssue(String id) {
            Player p=player(id);
            return p==null || joinSyncLocked(p)?"JOIN_SYNC_LOCKED":null;
        }
        public boolean permitted(String id,Catalog.Product p){Player player=player(id);return player!=null && player.isOnline() && !player.isDead() && player.hasPermission("domexchange.use") && player.hasPermission(p.permission());}
        public boolean canReceive(String id,byte[] item,int quantity){return planned(player(id),item,quantity)!=null;}
        public boolean canPay(String id,long yen){WalletBridge economy=wallet();Player player=player(id);return economy!=null && economy.available() && player!=null && economy.has(player,yen);}
        public boolean debit(String id,long yen){WalletBridge economy=wallet();Player player=player(id);return economy!=null && economy.available() && player!=null && economy.debit(player,yen);}
        public Runnable prepareDelivery(String id,byte[] item,int quantity) {
            if(!Bukkit.isPrimaryThread())throw new IllegalStateException("main thread required");
            Player p=player(id);ItemStack[] after=planned(p,item,quantity);
            if(after==null)throw new IllegalStateException("capacity changed");
            return ()->p.getInventory().setStorageContents(after);
        }
    }
}
