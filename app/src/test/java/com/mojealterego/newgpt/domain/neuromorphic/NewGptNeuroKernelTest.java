package com.mojealterego.newgpt.domain.neuromorphic;

import org.junit.Test;
import static org.junit.Assert.*;
import java.util.concurrent.TimeUnit;

public final class NewGptNeuroKernelTest {
    @Test public void statefulFramesNeverReplayCachedOutput() {
        try(NewGptNeuroKernel kernel=new NewGptNeuroKernel(500)){
            double[] input=new double[16];input[0]=0.3;
            assertEquals(NewGptNeuroKernel.Status.COMMITTED,kernel.execute(input,"a",1,0.7,2,0.8).status);
            NewGptNeuroKernel.Result repeated=kernel.execute(input,"a",1,0.7,2,0.8);
            assertEquals(NewGptNeuroKernel.Status.COMMITTED,repeated.status);
            assertEquals(0,repeated.cacheHits);
            assertEquals(NewGptNeuroKernel.Status.COMMITTED,kernel.execute(input,"b",1,0.7,2,0.8).status);
            assertEquals(NewGptNeuroKernel.Status.COMMITTED,kernel.execute(input,"a",2,0.7,2,0.8).status);
        }
    }
    @Test public void queueAndFiniteVectors() throws Exception {
        try(NewGptNeuroKernel kernel=new NewGptNeuroKernel(500)){
            NewGptNeuroKernel.Result result=kernel.submit(NewGptNeuroKernel.Lane.P_CRITICAL,
                new double[16],"diagnostic",0,0.75,3.2,0.8).get(3,TimeUnit.SECONDS);
            assertEquals(36,result.output.length);
            for(double v:result.output)assertTrue(Double.isFinite(v));
        }
    }
    @Test(expected=IllegalArgumentException.class)
    public void rejectInvalidSignal(){
        try(NewGptNeuroKernel kernel=new NewGptNeuroKernel(500)){
            double[] signal=new double[16];signal[1]=Double.NaN;
            kernel.execute(signal,"a",1,0.7,2,0.8);
        }
    }
}