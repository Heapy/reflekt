package perf;

public class FirstUse {
    public static void main(String[] args) {
        long start = System.nanoTime();
        Sample result = WorkloadKt.firstUse(Sample.class, 1234);
        long elapsed = System.nanoTime() - start;
        if (result.getNumber() != 1234) throw new AssertionError();
        System.out.println(elapsed);
    }
}
