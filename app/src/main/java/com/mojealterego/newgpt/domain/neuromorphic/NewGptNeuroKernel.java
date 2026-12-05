package com.mojealterego.newgpt.domain.neuromorphic;

import java.util.Arrays;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Software LIF processor: 16 inputs -> 36 diagnostic projections.
 * P/E represent software queues, never additional hardware cores.
 * Time budgets are cooperative and best-effort, not hard realtime guarantees.
 */
public final class NewGptNeuroKernel implements AutoCloseable {
    public enum Status { COMMITTED, /** Retained for API compatibility; stateful frames are never cache hits. */ CACHE_HIT, BUDGET_EXCEEDED }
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
    private final Node[] nodes=new Node[68];
    private final ThreadPoolExecutor pQueue,eQueue;
    private final AtomicBoolean closed=new AtomicBoolean();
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
        Runnable action=new Runnable() {
            @Override public void run() {
                if(answer.isCancelled())return;
                try{answer.complete(execute(input,scope,epoch,warmth,speedup,criticality));}
                catch(Throwable e){answer.completeExceptionally(e);}
            }
        };
        CompletableFutureTask task=new CompletableFutureTask(answer,action);
        try {
            (lane==Lane.P_CRITICAL?pQueue:eQueue).execute(task);
        } catch (RejectedExecutionException rejected) {
            answer.completeExceptionally(new RejectedExecutionException("Kernel queue is full or closed."));
        }
        return answer;
    }
    public synchronized Result execute(double[] signals,String scope,long epoch,
                                       double warmth,double speedup,double criticality) {
        if(closed.get())throw new RejectedExecutionException("Kernel closed");
        double[] input=validate(signals,scope,epoch,warmth,speedup,criticality);
        long start=System.nanoTime();
        double score=0.45*warmth+0.35*Math.min(1,speedup/4)+0.20*criticality;
        // This kernel mutates LIF state on every frame; replaying cached output would skip state transitions.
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
            tick--;return new Result(Status.BUDGET_EXCEEDED,new double[36],score,elapsed,0,0);
        }
        return new Result(Status.COMMITTED,result,score,elapsed,0,0);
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
    @Override public void close(){
        if(!closed.compareAndSet(false,true))return;
        for(Runnable queued:pQueue.shutdownNow())completeDropped(queued);
        for(Runnable queued:eQueue.shutdownNow())completeDropped(queued);
    }
    private static void completeDropped(Runnable queued) {
        if(queued instanceof CompletableFutureTask task)
            task.answer.completeExceptionally(new CancellationException("Kernel closed before queued work started."));
    }
    private static final class CompletableFutureTask implements Runnable {
        final CompletableFuture<Result> answer;
        final Runnable action;
        CompletableFutureTask(CompletableFuture<Result> answer,Runnable action){this.answer=answer;this.action=action;}
        @Override public void run(){action.run();}
    }
}