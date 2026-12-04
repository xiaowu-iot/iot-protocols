package io.github.xiaowuiot.protocol.codec.util;

import io.netty.channel.ChannelFuture;
import io.netty.util.concurrent.BlockingOperationException;
import io.netty.util.concurrent.Future;

import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * 等待 Netty 的 Future，不钉住虚拟线程的载体线程。
 * <p>
 * Netty 的 {@code sync()} / {@code await()} 内部是 {@code synchronized} + {@code Object.wait()}，
 * 在 JDK 21~23 的虚拟线程上调用会把载体线程钉住，启停服务、连主链路这类等待一多，载体线程就被占满。
 * 这里改成监听器回调 + {@link CompletableFuture}，等待走的是 {@code LockSupport.park}，虚拟线程可以正常让出。
 * 普通平台线程上用起来和 {@code sync()} 一样。
 */
public final class NettyFutures {

    private NettyFutures() {
    }

    /**
     * 转成 {@link CompletableFuture}：成功、失败、取消都会传过去
     */
    public static <V> CompletableFuture<V> toCompletable(Future<V> f) {
        CompletableFuture<V> cf = new CompletableFuture<>();
        f.addListener(x -> {
            if (f.isSuccess()) {
                cf.complete(f.getNow());
            } else if (f.isCancelled()) {
                cf.cancel(false);
            } else {
                cf.completeExceptionally(f.cause());
            }
        });
        return cf;
    }

    /**
     * 等到完成，失败时原样抛出原因（和 {@code sync()} 一样，受检异常也直接抛，比如端口被占用的 BindException）
     */
    public static <V> V sync(Future<V> f) throws InterruptedException {
        checkDeadlock(f);
        try {
            return toCompletable(f).get();
        } catch (ExecutionException e) {
            throw NettyFutures.<RuntimeException>sneakyThrow(e.getCause());
        }
    }

    /**
     * 不响应中断地等到完成，不抛失败原因（和 {@code awaitUninterruptibly()} 一样）。被中断时等完再恢复中断标志
     */
    public static void awaitUninterruptibly(Future<?> f) {
        checkDeadlock(f);
        CompletableFuture<?> cf = toCompletable(f);
        boolean interrupted = false;
        while (true) {
            try {
                cf.get();
                break;
            } catch (InterruptedException e) {
                interrupted = true;
            } catch (ExecutionException | CancellationException e) {
                break;
            }
        }
        if (interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    /**
     * 最多等 timeout，不响应中断。返回是否在时间内完成
     */
    public static boolean awaitUninterruptibly(Future<?> f, long timeout, TimeUnit unit) {
        checkDeadlock(f);
        CompletableFuture<?> cf = toCompletable(f);
        long deadline = System.nanoTime() + unit.toNanos(timeout);
        boolean interrupted = false;
        try {
            while (true) {
                long left = deadline - System.nanoTime();
                if (left <= 0) {
                    return cf.isDone();
                }
                try {
                    cf.get(left, TimeUnit.NANOSECONDS);
                    return true;
                } catch (InterruptedException e) {
                    interrupted = true;
                } catch (ExecutionException | CancellationException e) {
                    return true;
                } catch (TimeoutException e) {
                    return false;
                }
            }
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    /**
     * 在这条连接自己的 IO 线程里等它的操作完成会死锁，和 Netty 一样直接报错
     */
    private static void checkDeadlock(Future<?> f) {
        if (!f.isDone() && f instanceof ChannelFuture && ((ChannelFuture) f).channel().eventLoop().inEventLoop()) {
            throw new BlockingOperationException(f.toString());
        }
    }

    @SuppressWarnings("unchecked")
    private static <T extends Throwable> T sneakyThrow(Throwable t) throws T {
        throw (T) t;
    }
}
