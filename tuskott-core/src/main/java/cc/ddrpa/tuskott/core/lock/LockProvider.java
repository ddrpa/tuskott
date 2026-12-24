package cc.ddrpa.tuskott.core.lock;

public interface LockProvider {

    boolean acquire(String id);

    void release(String id);
}
