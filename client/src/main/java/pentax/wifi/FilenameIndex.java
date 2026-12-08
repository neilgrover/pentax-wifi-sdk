package pentax.wifi;
import java.util.*;import java.util.concurrent.*;import java.util.function.Consumer;
/** One bounded, independent filename read at a time. No image metadata or writes. */
public final class FilenameIndex<T> implements AutoCloseable {
 public interface Read<T> {List<T> filenames(String storage)throws Exception;}
 private final Read<T> read;private final Consumer<String> diagnostics;private final ExecutorService worker=Executors.newSingleThreadExecutor();private volatile List<T> snapshot=List.of();private Future<?> pending;private long next;private int failures;private boolean closed,loaded;private String card;
 public FilenameIndex(Read<T> read){this(read,message->{});}
 public FilenameIndex(Read<T> read,Consumer<String> diagnostics){this.read=read;this.diagnostics=diagnostics;}
 public synchronized void request(String storage,boolean refresh){if(closed||storage==null||pending!=null&&!pending.isDone())return;long now=System.nanoTime();if(storage.equals(card)&&!refresh&&(loaded||now<next||failures>=3))return;if(refresh)failures=0;if(!storage.equals(card)){snapshot=List.of();loaded=false;}card=storage;next=now+10_000_000_000L;pending=worker.submit(()->{long start=System.nanoTime();diagnostics.accept("JPEG filename read started: "+storage);try{List<T> result=List.copyOf(read.filenames(storage));synchronized(this){if(closed)return;snapshot=result;loaded=true;failures=0;}diagnostics.accept("JPEG filename read completed in "+((System.nanoTime()-start)/1_000_000)+"ms; files="+result.size());}catch(Exception e){synchronized(this){if(closed)return;failures++;}diagnostics.accept("JPEG filename read failed: "+e.getClass().getSimpleName()+" · "+e.getMessage());}});}
 public synchronized boolean loading(){return pending!=null&&(!pending.isDone()||!loaded&&failures>0&&failures<3);}
 public List<T> snapshot(){return snapshot;}
 public synchronized void close(){closed=true;snapshot=List.of();worker.shutdownNow();}
}
