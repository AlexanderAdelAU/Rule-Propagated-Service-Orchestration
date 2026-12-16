package org.btsn.services;

/** One ordinary business operation. Admission, waiting and token lifecycle belong to the host. */
public final class HaircutService {
    public boolean processToken(String data) throws InterruptedException {
        System.out.println("HAIRCUT START " + System.currentTimeMillis());
        Thread.sleep(2000);
        System.out.println("HAIRCUT END " + System.currentTimeMillis());
        return true;
    }
}
