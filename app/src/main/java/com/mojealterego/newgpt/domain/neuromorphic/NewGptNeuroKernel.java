package com.mojealterego.newgpt.domain.neuromorphic;

import java.security.MessageDigest;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Software LIF processor: 16 inputs -> 36 diagnostic projections.
 * P/E represent software queues, never additional hardware cores.
 * Time budgets are cooperative and best-effort, not hard realtime guarantees.
 */
public final class NewGptNeuroKernel implements AutoCloseable {
    public enum Status { COMMITTED, CACHE_HIT, BUDGET_EXCEEDED }
    public enum Lane { P_CRITICAL, E_BACKGROUND }

    public static final class Result {
        public final Status status;
        public final double[] output;
        public final double score, elapsedMs;
        public final int entries;
        public final long cacheHits;
        private Result(Status s,double[] o,double p,double ms,int entries,long hits){
            status=s;output=o.clone();score=p;elapsedMs=ms;this.entries=entries;cacheHits=hits;
        }
    }
    private static final class Node {
        double potential;
        int refractory;
        Node copy() { Node n=new Node(); n.potential=potential;n.refractory=refractory;return n; }
        double integrate(double drive,double phase,double threshold,double leak) {
            if(refractory>0){refractory--;potential*=leak*0.5;return 0;}
            potential=Math.max(-2.5,Math.min(2.5,potential*leak+drive*(0.85+0.15*Math.cos(phase))));
            if(Math.abs(potential)<threshold)return 0;
            double spike=Math.tanh(potential);potential*=0.25;refractory=1;return spike;
        }
    }
    private static final class Slot {
        final double[] input,output;final String scope;final long epoch;
        Slot(double[] i,double[] o,String s,long e){input=i.clone();output=o.clone();scope=s;epoch=e;}
    }
    private final Node[] nodes=new Node[68];
    private final Map<String,Slot> cache=new LinkedHashMap<String,Slot>(256,0.75f,true){
        @Override protected boolean removeEldestEntry(Map.Entry<String,Slot> e){return size()>256;}
    };
    private final ThreadPoolExecutor pQueue,eQueue;
    private final AtomicBoolean closed=new AtomicBoolean();
    private long hits;
    private long tick;
    private final long budgetNs;

    public NewGptNeuroKernel(double frameBudgetMs){
        if(!Double.isFinite(frameBudgetMs)||frameBudgetMs<0.05||frameBudgetMs>1000)
            throw new IllegalArgumentException("Invalid frame budget");
        budgetNs=(long)(frameBudgetMs*1_000_000);
        for(int i=0;i<nodes.length;i++)nodes[i]=new Node();
        pQueue=executor("newgpt-neuro-p");
        eQueue=executor("newgpt-neuro-e");
    }
    private static ThreadPoolExecutor executor(String name){
        return new ThreadPoolExecutor(1,1,0,TimeUnit.MILLISECONDS,
            new ArrayBlockingQueue<>(8),r->{Thread t=new Thread(r,name);t.setDaemon(true);return t;},
            new ThreadPoolExecutor.AbortPolicy());
    }
    public CompletableFuture<Result> submit(Lane lane,double[] signals,String scope,long epoch,
                                            double warmth,double speedup,double criticality) {
        if(closed.get())throw new RejectedExecutionException("Kernel closed");
        final double[] input=validate(signals,scope,epoch,warmth,speedup,criticality);
        final CompletableFuture<Result> answer=new CompletableFuture<>();
        (lane==Lane.P_CRITICAL?pQueue:eQueue).execute(()->{
            if(answer.isCancelled())return;
            try{answer.complete(execute(input,scope,epoch,warmth,speedup,criticality));}
            catch(Throwable e){answer.completeExceptionally(e);}
        });
        return answer;
    }
    public synchronized Result execute(double[] signals,String scope,long epoch,
                                       double warmth,double speedup,double criticality) {
        double[] input=validate(signals,scope,epoch,warmth,speedup,criticality);
        long start=System.nanoTime();
        double score=0.45*warmth+0.35*Math.min(1,speedup/4)+0.20*criticality;
        String key=key(input,scope,epoch);
        Slot slot=cache.get(key);
        if(slot!=null&&slot.epoch==epoch&&slot.scope.equals(scope)&&Arrays.equals(input,slot.input)){
            hits++;return new Result(Status.CACHE_HIT,slot.output,score,(System.nanoTime()-start)/1e6,cache.size(),hits);
        }
        Node[] snapshot=new Node[nodes.length];
        for(int i=0;i<nodes.length;i++)snapshot[i]=nodes[i].copy();
        long frame=++tick;
        double[] spikes=project(input,16,16,0,0,frame,0.52,0.85);
        double[] logicScene=project(spikes,16,12,16,1,frame,0.54,0.86);
        double[] graphic=project(concat(spikes,logicScene),28,10,28,2,frame,0.55,0.84);
        double[] physics=project(concat(logicScene,graphic),22,8,38,3,frame,0.57,0.85);
        double[] io=project(concat(logicScene,graphic,physics),30,6,46,4,frame,0.59,0.88);
        double[] result=concat(logicScene,graphic,physics,io);
        project(result,36,16,52,5,frame,0.60,0.82);
        double elapsed=(System.nanoTime()-start)/1e6;
        if(elapsed*1e6>budgetNs || Arrays.stream(result).anyMatch(v->!Double.isFinite(v))){
            for(int i=0;i<nodes.length;i++)nodes[i]=snapshot[i];
            tick--;return new Result(Status.BUDGET_EXCEEDED,new double[36],score,elapsed,cache.size(),hits);
        }
        cache.put(key,new Slot(input,result,scope,epoch));
        return new Result(Status.COMMITTED,result,score,elapsed,cache.size(),hits);
    }
    private double[] project(double[] x,int inputDim,int outputDim,int offset,int domain,long frame,
                             double threshold,double leak){
        if(x.length!=inputDim)throw new IllegalArgumentException("Dimension mismatch");
        double[] out=new double[outputDim];
        for(int r=0;r<outputDim;r++){
            double drive=0;double phase=(r+1)*1.61803398875+(domain+1)*0.618;
            for(int c=0;c<inputDim;c++){
                double w=Math.sin((r+1)*1.61803398875+(c+1)*(domain+1)*0.57)*0.64;
                if(domain>=2&&Math.abs(w)<0.12)continue;
                drive+=w*x[c];
            }
            Node n=nodes[offset+r];
            double spike=n.integrate(drive,frame*0.45+phase,threshold,leak);
            out[r]=0.72*spike+0.28*Math.tanh(n.potential);
        }
        return out;
    }
    private static double[] concat(double[]... spans){
        int size=0;for(double[] a:spans)size+=a.length;
        double[] out=new double[size];int at=0;
        for(double[] a:spans){System.arraycopy(a,0,out,at,a.length);at+=a.length;}
        return out;
    }
    private static double[] validate(double[] x,String scope,long epoch,double w,double s,double c){
        if(x==null||x.length!=16||scope==null||!scope.matches("[A-Za-z0-9._:-]{1,128}")||epoch<0)
            throw new IllegalArgumentException("Invalid input/scope/epoch");
        for(double v:x)if(!Double.isFinite(v)||Math.abs(v)>16)throw new IllegalArgumentException("Non-finite/out-of-range signals");
        if(!Double.isFinite(w)||w<0||w>1||!Double.isFinite(s)||s<0||s>4||!Double.isFinite(c)||c<0||c>1)
            throw new IllegalArgumentException("Invalid telemetry");
        return x.clone();
    }
    private static String key(double[] x,String scope,long epoch){
        try{
            MessageDigest md=MessageDigest.getInstance("SHA-256");
            md.update(scope.getBytes(StandardCharsets.UTF_8));
            ByteBuffer buffer=ByteBuffer.allocate(8+16*8).order(ByteOrder.BIG_ENDIAN);
            buffer.putLong(epoch);
            for(double v:x)buffer.putDouble(v);
            byte[] digest=md.digest(buffer.array());
            StringBuilder b=new StringBuilder(64);
            for(byte v:digest)b.append(String.format("%02x",v&0xff));
            return b.toString();
        }catch(Exception ex){throw new IllegalStateException(ex);}
    }
    @Override public void close(){
        if(closed.compareAndSet(false,true)){pQueue.shutdownNow();eQueue.shutdownNow();}
    }
}