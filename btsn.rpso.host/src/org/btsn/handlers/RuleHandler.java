package org.btsn.handlers;

import java.io.File;
import java.io.IOException;
import java.net.*;

import org.btsn.utils.BuildRuleBase;
import org.btsn.utils.CreateDirectory;
import org.btsn.utils.CreateFile;
import org.btsn.utils.StringFileIO;
import org.btsn.utils.XPathHelper;

/**
 * RuleHandler with Remote Host Support
 * FIXED: Sends commitment responses back to originating machine
 */
public class RuleHandler {

    // A rule message is one UDP datagram (RuleDeployer refuses any over 65,507 bytes); a smaller buffer cut
    // large fragments short, so the host could not parse them, never committed, and the deployment stalled.
    private static int MAX_WIRE_LENGTH = 65535;
    private static String incomingXMLrulePayLoad;
    static String controlFileName = "-ControlNodeRules.ruleml.xml";
    
    private DatagramSocket udpSocket;
    private volatile boolean running = true;
    private Thread receiverThread;
    
    // Track if running in remote mode
    private boolean isRemoteMode = false;
    
    // FIXED: Track the source of incoming rules
    private static ThreadLocal<InetAddress> lastSourceAddress = new ThreadLocal<>();
    private static ThreadLocal<String> lastRuleVersion = new ThreadLocal<>();

    /**
     * Constructor - creates UDP socket and starts receiver thread
     */
    public RuleHandler(String ruleChannel, String rulePort) throws RuntimeException, IOException {
        // Check if we're running in remote mode
        String remoteHost = System.getProperty("service.remote.host");
        if (remoteHost != null) {
            isRemoteMode = true;
            System.out.println("RuleHandler: Remote mode detected, will listen on all interfaces");
        }

        try {
            int port = Integer.parseInt(rulePort);
            
            if (isRemoteMode) {
                // REMOTE MODE: Bind to all interfaces (0.0.0.0)
                udpSocket = new DatagramSocket(port, InetAddress.getByName("0.0.0.0"));
                System.out.println("RuleHandler: Created UDP socket on port " + port + 
                    " listening on ALL INTERFACES (remote mode)");
            } else {
                // LOCAL MODE: Bind to localhost only
                udpSocket = new DatagramSocket(port, InetAddress.getLoopbackAddress());
                System.out.println("RuleHandler: Created UDP socket on port " + port + 
                    " listening on LOCALHOST ONLY (local mode)");
            }
            
            udpSocket.setSoTimeout(1000); // 1 second timeout for checking interrupts
            
            // Start receiver thread
            receiverThread = new Thread(new Runnable() {
                @Override
                public void run() {
                    receiveLoop();
                }
            });
            receiverThread.setName("RuleHandler-UDP-" + rulePort);
            receiverThread.start();
            
            System.out.println("Rule Handler is listening on UDP port: " + rulePort + 
                " (mode: " + (isRemoteMode ? "REMOTE" : "LOCAL") + ")");

        } catch (Exception e) {
            e.printStackTrace();
            System.err.println("Can't create UDP socket on port: " + rulePort);
            throw new IOException("Failed to create UDP socket for port: " + rulePort + ". Error: " + e.getMessage(), e);
        }
    }
    
    /**
     * UDP message receiving loop with remote source tracking
     */
    private void receiveLoop() {
        byte[] buffer = new byte[MAX_WIRE_LENGTH];
        
        while (running && !Thread.currentThread().isInterrupted()) {
            try {
                DatagramPacket rulePacket = new DatagramPacket(buffer, buffer.length);
                udpSocket.receive(rulePacket);
                
                // Log the source of the packet
                InetAddress sourceAddress = rulePacket.getAddress();
                int sourcePort = rulePacket.getPort();
                
                // FIXED: Store the source address for later use in sendSync
                lastSourceAddress.set(sourceAddress);
                
                incomingXMLrulePayLoad = new String(rulePacket.getData(), 0, rulePacket.getLength());
                
                if (isRemoteMode) {
                    System.err.println("Rule Handler received from " + sourceAddress.getHostAddress() + 
                        ":" + sourcePort + " - payload length: " + rulePacket.getLength());
                } else {
                    System.err.println("Rule Handler received: " + incomingXMLrulePayLoad);
                }
                
                // Process the message
                processRuleMessage(incomingXMLrulePayLoad);
                
                // Send acknowledgment back to sender if remote
                if (isRemoteMode) {
                    sendAcknowledgment(sourceAddress, sourcePort);
                }
                
            } catch (SocketTimeoutException e) {
                // Normal timeout, continue
            } catch (IOException e) {
                if (running) {
                    System.err.println("UDP receive error: " + e.getMessage());
                }
                break;
            }
        }
        
        System.out.println("RuleHandler receive loop terminated");
    }
    
    /**
     * Send acknowledgment back to remote sender
     */
    private void sendAcknowledgment(InetAddress sourceAddress, int sourcePort) {
        try {
            String ackMessage = "ACK:RULE_RECEIVED";
            byte[] ackData = ackMessage.getBytes();
            DatagramPacket ackPacket = new DatagramPacket(ackData, ackData.length, 
                sourceAddress, sourcePort);
            udpSocket.send(ackPacket);
            System.out.println("Sent acknowledgment to " + sourceAddress.getHostAddress());
        } catch (IOException e) {
            System.err.println("Failed to send acknowledgment: " + e.getMessage());
        }
    }
    
    /**
     * Process rule messages
     */
    private void processRuleMessage(String incomingXMLrulePayLoad) {
        try {
        	
        	System.err.println("=== RECEIVED XML PAYLOAD ===");
        	System.err.println(incomingXMLrulePayLoad);
        	System.err.println("=== END PAYLOAD ===");
        	
            String serviceName = XPathHelper.findXMLItem(incomingXMLrulePayLoad,
                    "//rulepayload/targetservice/serviceName/text()");
            String operationName = XPathHelper.findXMLItem(incomingXMLrulePayLoad,
                    "//rulepayload/targetservice/operationName/text()");
            String businessServiceName = XPathHelper.findXMLItem(incomingXMLrulePayLoad,
                    "//rulepayload/targetservice/businessService/text()");
            if (businessServiceName == null || businessServiceName.trim().isEmpty() ||
                    "null".equalsIgnoreCase(businessServiceName.trim())) {
                businessServiceName = serviceName;
            }

            System.out.println("Received rule payload packet.....for operation: " + operationName
                    + incomingXMLrulePayLoad);

            String xmlPath = "//rulepayload/header/ruleBaseVersion/text()";
            String ruleBaseVersion = XPathHelper.findXMLItem(incomingXMLrulePayLoad, xmlPath);
            
            // FIXED: Store the version for commitment response
            lastRuleVersion.set(ruleBaseVersion);
            
            // Also extract commitment count
            String commitmentPath = "//rulepayload/header/ruleBaseCommitment/text()";
            String commitmentCount = XPathHelper.findXMLItem(incomingXMLrulePayLoad, commitmentPath);
            
            // The names become folder and file names: refuse any that could leave the rule folder.
            for (String name : new String[] { serviceName, operationName, businessServiceName, ruleBaseVersion }) {
                if (!isSafeName(name)) {
                    System.err.println("RuleHandler: rule message refused - unsafe or missing name '" + name
                        + "' (service " + serviceName + ", operation " + operationName + ", version " + ruleBaseVersion + ")");
                    return;
                }
            }

            String path = new File("").getAbsolutePath();
            String rulePath = path + "/RuleFolder." + ruleBaseVersion;
            String operationRulePath = rulePath + "/" + operationName;

            String ruleFileName = serviceName + controlFileName;
            if (!CreateDirectory.createDirectory(operationRulePath)) {
                // Not fatal for the host: no commitment is sent, so the deployer reports the failure.
                System.err.println("RuleHandler: Unable to create rule directory " + operationRulePath
                    + " - rules not installed, no commitment sent");
                return;
            }
            CreateFile.createFile(operationRulePath + "/" + ruleFileName);
            xmlPath = "//rulepayload/rulefiledata/data/text()";
            String cdata = XPathHelper.findXMLItem(incomingXMLrulePayLoad, xmlPath);
            StringFileIO.writeStringToFile(cdata, operationRulePath + "/" + ruleFileName, cdata.length());

            System.out.println("Using canonical contract from business service: " + businessServiceName +
                    " (runtime target: " + serviceName + ")");
            BuildRuleBase.buildOperationRuleBase(serviceName, businessServiceName, operationName, ruleBaseVersion);

            // FIXED: Send commitment with version and count
         //   String commitmentMessage = "CONFIRMED:" + ruleBaseVersion + ":" + commitmentCount;
            String commitmentMessage = "<?xml version=\"1.0\"?>" +
            	    "<rulepayload>" +
            	    "<header>" +
            	    "<ruleBaseVersion>" + ruleBaseVersion + "</ruleBaseVersion>" +
            	    "<ruleBaseCommitment>" + commitmentCount + "</ruleBaseCommitment>" +
            	    "</header>" +
            	    "<targetservice>" +
            	    "<serviceName>" + serviceName + "</serviceName>" +
            	    "<operationName>" + operationName + "</operationName>" +
            	    "</targetservice>" +
            	    "</rulepayload>";
            // Register the version before committing: the deployer fires tokens as soon as every host has
            // committed, and a token arriving before registration would be dropped as an unknown version.
            // Record the version's buffer before the version is committed, so it is known before the version's first
            // token arrives; that token's lease makes it count.
            QueueCapacity.install(serviceName, operationName, ruleBaseVersion, QueueCapacity.parse(cdata));
            ServiceLoader.setRuleVersion(ruleBaseVersion, true);
            sendCommitment(commitmentMessage);
            
        } catch (Exception e) {
            System.err.println("Error processing rule message: " + e.getMessage());
            e.printStackTrace();
        }
    }
    
    /** A name that is safe as one folder or file name: present, no path separators, no "..", no control characters. */
    static boolean isSafeName(String name) {
        if (name == null || name.trim().isEmpty() || name.contains("..")) return false;
        for (char c : name.toCharArray()) {
            if (c < 0x20 || c == '/' || c == '\\' || c == ':' || c == 0x7f) return false;
        }
        return true;
    }

    /**
     * Send commitment back to the originating machine
     * Always uses version-based port (35000 + version number)
     *
     * Sent from a new socket, as before. On Windows that bind can fail with "Address already
     * in use"; an idle host then hits the same clash on every retry and the commitment barrier
     * never completes, so only then is the rule handler's own socket used instead. Using that
     * socket for every commitment made the first reply from a service go missing each run.
     */
    private void sendCommitment(String commitmentMessage) {
        DatagramSocket ms = null;
        boolean ownSocket = false;
        try {
            try {
                ms = new DatagramSocket();
                ownSocket = true;
            } catch (SocketException bindFailed) {
                if (udpSocket == null || udpSocket.isClosed()) throw bindFailed;
                System.err.println("sendCommitment: new socket failed (" + bindFailed.getMessage()
                    + "); sending through the rule handler's socket");
                ms = udpSocket;
            }
            
            InetAddress targetAddress;
            int targetPort;
            
            InetAddress sourceAddr = lastSourceAddress.get();
            String version = lastRuleVersion.get();
            
            // Always use version-based port (35000 + version number)
            targetPort = calculateCommitmentPort(version);
            
            if (sourceAddr != null && !sourceAddr.isLoopbackAddress()) {
                // Remote mode: send back to source
                targetAddress = sourceAddr;
                System.out.println("Sending commitment to remote source: " + 
                    targetAddress.getHostAddress() + ":" + targetPort);
            } else {
                // Local mode: send to localhost
                targetAddress = InetAddress.getLoopbackAddress();
                System.out.println("Sending commitment to localhost:" + targetPort);
            }
            
            // Convert XML to simple format if needed
            String messageToSend = commitmentMessage;
            if (commitmentMessage.contains("<ruleBaseVersion>") && commitmentMessage.contains("<ruleBaseCommitment>")) {
                try {
                    // Extract version and commitment from XML
                    String extractedVersion = commitmentMessage.substring(
                        commitmentMessage.indexOf("<ruleBaseVersion>") + 17,
                        commitmentMessage.indexOf("</ruleBaseVersion>")
                    );
                    String extractedCommitment = commitmentMessage.substring(
                        commitmentMessage.indexOf("<ruleBaseCommitment>") + 20,
                        commitmentMessage.indexOf("</ruleBaseCommitment>")
                    );
                    
                    // Create the simple format expected by RuleDeployer
                    messageToSend = "CONFIRMED:" + extractedVersion + ":" + extractedCommitment;
                    System.out.println("Converted XML to simple format: " + messageToSend);
                } catch (Exception e) {
                    System.err.println("Error extracting from XML, using original: " + e.getMessage());
                }
            }
            
            byte[] data = messageToSend.getBytes();
            DatagramPacket dp = new DatagramPacket(data, data.length, targetAddress, targetPort);
            
            ms.send(dp);
            System.out.println("Sent commitment response: " + messageToSend + 
                " to " + targetAddress.getHostAddress() + ":" + targetPort);
            
        } catch (SocketException se) {
            System.err.println("Socket error in sendCommitment: " + se.getMessage());
        } catch (IOException ie) {
            System.err.println("IO error in sendCommitment: " + ie.getMessage());
        } finally {
            if (ownSocket && ms != null) {
                ms.close();
            }
        }
    }
    
    /**
     * Calculate commitment listener port based on version
     * Must match RulePropagation's calculation
     */
    private int calculateCommitmentPort(String version) {
        int BASE_CONFIRMATION_PORT = 35000;
        
        try {
            // Extract numeric part from version (e.g., "v003" -> 3)
            String numericPart = version.replaceAll("[^0-9]", "");
            if (!numericPart.isEmpty()) {
                int versionNumber = Integer.parseInt(numericPart);
                return BASE_CONFIRMATION_PORT + versionNumber;
            }
        } catch (NumberFormatException e) {
            System.err.println("Could not parse version number from: " + version);
        }
        
        // Fallback: use hash-based offset
        int hashOffset = Math.abs(version.hashCode() % 100) + 1;
        return BASE_CONFIRMATION_PORT + hashOffset;
    }
    
    /**
     * Old sendSync method - deprecated, use sendCommitment instead
     */
    public static void sendSync(String rChannel, String rPort, String buildVersion) {
        // This method is no longer used - replaced by sendCommitment
        System.out.println("Warning: sendSync called but deprecated - use sendCommitment instead");
    }
    
    /**
     * Shutdown the RuleHandler
     */
    public void shutdown() {
        running = false;
        
        if (udpSocket != null && !udpSocket.isClosed()) {
            udpSocket.close();
            System.out.println("RuleHandler: UDP socket closed");
        }
        
        if (receiverThread != null) {
            receiverThread.interrupt();
            try {
                receiverThread.join(1000);
            } catch (InterruptedException e) {
                // Ignore
            }
        }
    }
}