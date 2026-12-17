package net.domcraft.exchange;

/** Pure storage-only plan; copies every stack before changing amounts. */
public final class StoragePlanner {
    private StoragePlanner(){}
    public interface Stacks<T> {
        T copy(T value);
        boolean empty(T value);
        boolean similar(T a,T b);
        int amount(T value);
        int maximum(T value);
        void amount(T value,int n);
    }
    public static <T> T[] plan(T[] source,T item,int quantity,int inventoryMaximum,Stacks<T> stacks) {
        int maximum=Math.min(stacks.maximum(item),inventoryMaximum);
        if(quantity<=0 || maximum<=0 || stacks.empty(item))return null;
        T[] result=source.clone();
        for(int i=0;i<source.length;i++)result[i]=stacks.empty(source[i])?null:stacks.copy(source[i]);
        for(int i=0;i<result.length && quantity>0;i++)if(result[i]!=null && stacks.similar(result[i],item)) {
            int limit=Math.min(maximum,stacks.maximum(result[i]));
            int n=Math.min(quantity,Math.max(0,limit-stacks.amount(result[i])));
            stacks.amount(result[i],stacks.amount(result[i])+n);quantity-=n;
        }
        for(int i=0;i<result.length && quantity>0;i++)if(result[i]==null) {
            int n=Math.min(quantity,maximum);result[i]=stacks.copy(item);stacks.amount(result[i],n);quantity-=n;
        }
        return quantity==0?result:null;
    }
}
