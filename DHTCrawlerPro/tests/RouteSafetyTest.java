// SPDX-License-Identifier: GPL-3.0-only
// DHT Crawler Pro – Copyright (C) 2026 Jonathan Jackson – torusapps.com
// Forks must keep the torusapps.com credit. See NOTICE.
package uk.jj.dhtcrawler;

import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.Socket;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/** JVM regression tests. Synthetic resolver and unconnected sockets, no internet needed. */
public class RouteSafetyTest {
    private static void verify(boolean ok, String reason) {
        if (!ok) throw new AssertionError(reason);
    }
    private static void mustFail(Runnable action, String reason) {
        try { action.run(); } catch (Exception expected) { return; }
        throw new AssertionError(reason);
    }

    private static final class TestRoute extends DhtRoute {
        volatile boolean allowed = true, failBind, blockBind;
        volatile Socket last;
        int dnsCount;
        CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
        @Override protected boolean permitted() { return allowed; }
        @Override protected List<InetAddress> resolveHost(String host) {
            dnsCount++;
            return List.of(InetAddress.getLoopbackAddress());
        }
        @Override protected void bind(DatagramSocket s) { if (failBind) throw new IllegalStateException(); }
        @Override protected void bind(Socket s) {
            last = s;
            if (failBind) throw new IllegalStateException();
            if (blockBind) {
                entered.countDown();
                try { release.await(3,TimeUnit.SECONDS); } catch (InterruptedException ignored) {}
            }
        }
    }

    public static void main(String[] args) throws Exception {
        int cases = 0;
        for (int i=0; i<256; ++i) {
            boolean vpn=(i&1)!=0, wifi=(i&2)!=0, cellular=(i&4)!=0, metered=(i&8)!=0;
            boolean wired=(i&16)!=0, required=(i&32)!=0, optIn=(i&64)!=0, wifiOnly=(i&128)!=0;
            DhtLink link=new DhtLink(vpn,wifi,cellular,metered,wired);
            boolean permitted=link.blocker(required,optIn,wifiOnly)==null;
            if (wifiOnly && (!wifi || wired || cellular)) verify(!permitted,"Wi-Fi only");
            if (required && !vpn) verify(!permitted,"VPN required");
            if (metered && !optIn) verify(!permitted,"Metered without consent");
            if (cellular || metered || !(wifi || wired)) verify(link.getMobileBudget(),"Metering");
            if (vpn && wifi && !cellular && !wired && !metered) verify(permitted,"Permitted Wi-Fi");
            cases++;
        }
        TestRoute route=new TestRoute();
        DatagramSocket udp=route.datagram();
        Socket tcp=route.stream();
        verify(route.dns("offline.invalid").size()==1,"Injected DNS");
        route.allowed=false;
        mustFail(route::verify,"Revocation");
        verify(udp.isClosed() && tcp.isClosed() && route.getRevoked(),"All resources closed");
        route.allowed=true;
        mustFail(route::stream,"Cannot reuse a revoked route");
        mustFail(() -> route.dns("offline.invalid"),"No DNS after revocation");
        verify(route.dnsCount==1,"No fallback resolver");
        TestRoute failed=new TestRoute();
        failed.failBind=true;
        mustFail(failed::stream,"No unbound TCP fallback");
        verify(failed.last.isClosed(),"Failed TCP closed");
        mustFail(failed::datagram,"No unbound UDP fallback");

        TestRoute racing=new TestRoute();
        racing.blockBind=true;
        AtomicBoolean escaped=new AtomicBoolean();
        Thread worker=new Thread(() -> {
            try { racing.stream(); escaped.set(true); } catch (Exception expected) {}
        });
        worker.start();
        verify(racing.entered.await(3,TimeUnit.SECONDS),"Bind started");
        racing.close();
        racing.release.countDown();
        worker.join(3000);
        verify(!worker.isAlive() && racing.last.isClosed() && !escaped.get(),"Revocation during bind");

        TestRoute manual=new TestRoute();
        AtomicBoolean cancelled=new AtomicBoolean(true);
        mustFail(() -> AvailabilityCheck.INSTANCE.lookup("0".repeat(40),cancelled,manual),"Cancelled lookup");
        verify(manual.dnsCount==0,"No DNS on a cancelled check");
        manual.close();
        System.out.println("PASS: "+cases+" network cases, bind failure, TCP/UDP shutdown, cancellation and route-change race.");
    }
}
