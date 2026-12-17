package locallink.mobile.transport;

import locallink.mobile.core.*;
import locallink.mobile.links.Links;
import locallink.mobile.text.Markdown;
import locallink.transport.Control;
import locallink.transport.Node;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.*;
import java.security.cert.X509Certificate;
import java.time.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;

/** Executes the Android backend against the real, unchanged desktop backend. No browser is opened. */
public final class MobileChecks {
    static void check(boolean value,String description) { if (!value) throw new AssertionError(description); }
    static final class TestClock extends Clock {
        Instant now=Instant.now();
        public Instant instant() { return now; }
        public ZoneId getZone() { return ZoneOffset.UTC; }
        public Clock withZone(ZoneId zone) { return this; }
    }
    static TlsIdentity identity(Path root,String name) throws Exception {
        Files.createDirectories(root);
        Path file=root.resolve(name+".p12");
        String password=Data.token();
        String exe=System.getProperty("os.name").startsWith("Windows")?"keytool.exe":"keytool";
        ProcessBuilder command=new ProcessBuilder(Paths.get(System.getProperty("java.home"),"bin",exe).toString(),"-genkeypair","-noprompt",
                "-alias","device","-keystore",file.toString(),"-storetype","PKCS12","-storepass:env","LL_TEST_PASSWORD",
                "-keyalg","EC","-groupname","secp256r1","-dname","CN=Mobile test","-validity","30");
        command.environment().put("LL_TEST_PASSWORD",password);
        command.redirectOutput(ProcessBuilder.Redirect.DISCARD).redirectError(ProcessBuilder.Redirect.DISCARD);
        check(command.start().waitFor()==0,"certificate generation");
        KeyStore store=KeyStore.getInstance("PKCS12");
        try (InputStream input=Files.newInputStream(file)) { store.load(input,password.toCharArray()); }
        return new TlsIdentity((PrivateKey)store.getKey("device",password.toCharArray()),(X509Certificate)store.getCertificate("device"));
    }
    public static void main(String[] args) throws Exception {
        Path base=Files.createTempDirectory("locallink-mobile-tests-");
        try {
            storage(base.resolve("storage"));
            interoperability(base.resolve("network"));
            System.out.println("PASS All Android backend checks");
        } finally {
            try (java.util.stream.Stream<Path> paths=Files.walk(base)) {
                for (Path path:paths.sorted(Comparator.reverseOrder()).toArray(Path[]::new)) Files.delete(path);
            }
        }
    }
    static void storage(Path root) throws Exception {
        TestClock clock=new TestClock();
        History a=new History(root.resolve("a"),clock),b=new History(root.resolve("b"),clock);
        String body="# Привет 🌱\r\n\r\n- **важно**\r\nhttps://example.org/путь\r\n\r\n```java\nint x=1;\n```\n";
        History.Entry e=a.outgoing("desktop",body,1);
        b.receive(e.id(),"phone",e.created(),e.expires(),body);
        check(!e.link(),"paragraph is text");
        check(Arrays.equals(Files.readAllBytes(a.file(e.id())),body.getBytes(StandardCharsets.UTF_8)),"lossless source Markdown");
        check(Arrays.equals(Files.readAllBytes(a.file(e.id())),Files.readAllBytes(b.file(e.id()))),"same bytes on both sides");
        check(!b.receive(e.id(),"phone",e.created(),e.expires(),body).first(),"text duplicate receipt");
        for (String invalid:new String[]{"https://a.org https://b.org","https://a.org\nпояснение","javascript:alert(1)","file:///tmp/x","https://x:65536","https://u:p@example.org"})
            check(!Links.singleUrl(invalid).isPresent(),"text classification: "+invalid);
        check(Links.singleUrl("https://пример.рф:443/путь?q=да#часть").get().getHost().startsWith("xn--"),"IDN normalization");
        String html=Markdown.render("# Заголовок\n\n- **текст**\n<script>alert(1)</script>\n<img src='https://invalid'>");
        check(html.contains("<li><b>текст</b>")&&!html.contains("<script>")&&!html.contains("<img"),"inert formatted preview");
        String snippets=Markdown.render("3. `три`\n4. текст\n```\n  a < b\n```");
        check(snippets.contains("3. <tt>три</tt><br>4. текст") &&
                snippets.contains("<tt>&nbsp;&nbsp;a&nbsp;&lt;&nbsp;b<br></tt>"),"ordered list and escaped code block");
        try { a.outgoing("desktop",String.join("",Collections.nCopies(32769,"Я")),24); throw new AssertionError("size bypass"); }
        catch (IllegalArgumentException expected) {}
        History.Entry max=a.outgoing("desktop",String.join("",Collections.nCopies(32768,"Я")),24);
        check(Files.size(a.file(max.id()))==65536,"64 KiB Unicode boundary");
        History.Entry link=a.outgoing("desktop","https://example.org/",24);
        b.receive(link.id(),"phone",link.created(),0,link.url());
        b.clear("phone");
        b=new History(root.resolve("b"),clock);
        check(!b.receive(link.id(),"phone",link.created(),0,link.url()).first(),"clear retains receipt across restart");
        check(b.rows("phone","all",50,0).isEmpty(),"clear does not resurrect content");
        Path expired=a.file(e.id()); clock.now=clock.now.plus(Duration.ofHours(1)); a.purge();
        check(!Files.exists(expired),"expiry deletes md");
        check(a.get(link.id()).link(),"links do not expire");
        try { b.receive(e.id(),"phone",e.created(),e.expires(),body); throw new AssertionError("expired replay accepted"); }
        catch (IllegalArgumentException expected) {}
        String form=Data.form(Data.fields("body",body,"link","https://x/?a=1&b=%+"));
        check(body.equals(Data.parse(form).get("body")),"wire roundtrip");
        try { Data.parse("body=a&body=b"); throw new AssertionError("duplicate keys accepted"); } catch (IllegalArgumentException expected) {}
        System.out.println("PASS Routing, UTF-8/CRLF, safe Markdown, bounds, TTL, persistent receipts");
    }
    static void interoperability(Path root) throws Exception {
        TlsIdentity identity=identity(root,"phone");
        TlsIdentity stranger=identity(root,"stranger");
        AtomicInteger received=new AtomicInteger();
        MobileNode.Listener listener=new MobileNode.Listener() {
            public void changed() {}
            public void received(History.Entry e,String body) { received.incrementAndGet(); }
        };
        Path desktopRoot=root.resolve("desktop"),mobileRoot=root.resolve("mobile");
        MobileNode phone=null;
        try (Node desktop=Node.start(desktopRoot,"Рабочий ПК","127.0.0.1",0,true)) {
            Control pc=new Control(desktopRoot);
            Map<String,String> invite=pc.call("invite");
            String address=invite.get("addresses");
            phone=new MobileNode(mobileRoot,"Android",identity,0,listener);
            try { phone.pair("0000-0000-0000-0000",address); throw new AssertionError("wrong code accepted"); } catch (IOException expected) {}
            phone.pair(invite.get("code"),address);
            check(phone.paired()&&phone.peerName().equals("Рабочий ПК"),"actual desktop pairing");
            phone.hello();
            String body="## С телефона\r\n\r\n- **Текст** с кириллицей 🌱\n- https://example.org\n";
            History.Entry sent=phone.prepare(body,24);
            phone.deliver(sent.id());
            check(pc.call("read",Map.of("id",sent.id().toString())).get("body").equals(body),"phone → desktop exact text");
            check(phone.history.get(sent.id()).state().equals("sent"),"ack drives sent state");
            History.Entry link=phone.prepare("https://example.org/a?x=1&lang=ru#top",24);
            phone.deliver(link.id());
            check(pc.call("history",Map.of("filter","link")).get("rows").contains(link.id().toString()),"desktop routes mobile link");
            phone.history.state(link.id(),"pending"); phone.deliver(link.id());
            check(pc.call("history",Map.of("filter","link")).get("rows").split("\n").length==1,"ambiguous ack retry deduplicates");
            Map<String,String> reply=pc.call("send",Map.of("body","# С компьютера\n\nКириллица\nhttps://example.net"));
            UUID incoming=UUID.fromString(reply.get("id"));
            check(reply.get("state").equals("sent")&&phone.history.body(incoming).startsWith("# С компьютера"),"desktop → phone TLS and Markdown");
            Map<String,String> incomingLink=pc.call("send",Map.of("body","https://example.net/phone"));
            check(received.get()==2,"one incoming UI event per message");
            phone.clear();
            // Direct protocol retry with the desktop identity exercises durable receipts after clear below.
            String trustedPin=phone.peerPin();
            String host=phone.address().split(":")[0]; int pcPort=Integer.parseInt(phone.address().split(":")[1]);
            try { Wire.post(host,pcPort,"hello",Data.fields("port","12345"),identity,"0".repeat(64)); throw new AssertionError("wrong server pin accepted"); }
            catch (IOException expected) {}
            try { Wire.post("127.0.0.1",phone.port(),"hello",Data.fields("port","12345"),stranger,identity.pin); throw new AssertionError("unknown client accepted"); }
            catch (IOException expected) {}
            int port=phone.port(); phone.close(); phone=null;
            phone=new MobileNode(mobileRoot,"Android",identity,port,listener);
            phone.hello(); check(phone.paired()&&phone.peerPin().equals(trustedPin),"persistent pairing and restart");
            check(phone.history.rows(trustedPin,"all",50,0).isEmpty(),"history clear persists");
            String desktopPassword=locallink.core.Data.load(desktopRoot.resolve("identity.properties")).getProperty("password");
            KeyStore desktopKeys=KeyStore.getInstance("PKCS12");
            try (InputStream input=Files.newInputStream(desktopRoot.resolve("identity.p12"))) { desktopKeys.load(input,desktopPassword.toCharArray()); }
            TlsIdentity pcIdentity=new TlsIdentity((PrivateKey)desktopKeys.getKey("locallink",desktopPassword.toCharArray()),(X509Certificate)desktopKeys.getCertificate("locallink"));
            Map<String,String> duplicate=Wire.post("127.0.0.1",phone.port(),"message",Data.fields("port",""+pcPort,"id",incomingLink.get("id"),"created",""+System.currentTimeMillis(),"expires","0","body","https://example.net/phone"),pcIdentity,identity.pin);
            check(duplicate.get("action").equals("duplicate")&&received.get()==2,"replay after clear/restart does not open browser");
            // Pin discovery must not trust an unauthenticated new host; TLS still checks the exact certificate.
            Properties stored=Data.load(mobileRoot.resolve("peer.properties"));
            phone.close(); phone=null;
            Data.save(mobileRoot.resolve("peer.properties"),propsWith(stored,"host","127.0.0.2"));
            phone=new MobileNode(mobileRoot,"Android",identity,port,listener); phone.hello();
            check(phone.address().startsWith("127.0.0.1:"),"rediscovery after address change");
            System.out.println("PASS Real desktop mTLS pairing, bidirectional delivery, acknowledgements, retry, wrong pins, restart, rediscovery");
        } finally { if (phone!=null) phone.close(); }
    }
    static Map<String,String> propsWith(Properties properties,String key,String value) {
        Map<String,String> map=new HashMap<>(); properties.forEach((k,v)->map.put(k.toString(),v.toString())); map.put(key,value); return map;
    }
}
