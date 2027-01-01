package org.btsn.base;

import org.btsn.json.JsonResponseBuilder;
import org.btsn.json.JsonTokenParser;
import org.btsn.utils.SequenceUtils;
import org.btsn.utils.TimeStampUtils;
import org.btsn.exceptions.ServiceProcessingException;

/**
 * Abstract base class for all healthcare services
 * Handles common functionality like JSON processing and token parsing
 */
public abstract class BaseHealthcareService {
    
    protected final String sequenceID;
    protected final String placeId;
    protected final JsonTokenParser tokenParser;
    protected final JsonResponseBuilder responseBuilder;
    
    /**
     * Constructor that all services must implement
     */
    public BaseHealthcareService(String sequenceID, String serviceType) {
        this.sequenceID = sequenceID;
        this.placeId = serviceType.toUpperCase() + "_PLACE_" + sequenceID;
        this.tokenParser = new JsonTokenParser(placeId);
        this.responseBuilder = new JsonResponseBuilder();
        
        // Service-specific setup (Treatment keeps its own file database)
        setupServiceDatabase();
        
        System.out.printf("[%s] %s initialized for sequence: %s\n", 
            placeId, this.getClass().getSimpleName(), sequenceID);
    }
    
    /**
     * Main processing method - template method pattern
     * Each service implements processServiceSpecificAssessment()
     */
    @SuppressWarnings("unchecked")
    public String processAssessment(String inputData) {
        System.out.printf("[%s] Processing assessment for sequence %s with data: %s\n", 
            placeId, sequenceID, inputData);
        
        try {
            // Parse incoming data using common parser
            TokenInfo tokenInfo = tokenParser.parseIncomingToken(inputData);
            
            System.out.printf("[%s] Extracted: Patient=%s, Indication=%s\n", 
                placeId, tokenInfo.getPatientId(), tokenInfo.getIndication());
            
            // Let the specific service do its work
            ServiceAssessment assessment = processServiceSpecificAssessment(tokenInfo);
            
            // Build JSON response using common builder
            String jsonResponse = responseBuilder
                .setServiceType(getServiceResultsKey())
                .setTokenInfo(tokenInfo)
                .setAssessment(assessment)
                .setPlaceId(placeId)
                .setSequenceId(sequenceID)
                .setStatus(getCompletionStatus())
                .build();
            
            System.out.printf("[%s] Assessment completed successfully\n", placeId);
            // Publish the logical result contract; the host supplies runtime metadata.
            org.json.simple.JSONObject response = (org.json.simple.JSONObject)
                new org.json.simple.parser.JSONParser().parse(jsonResponse);
            org.json.simple.JSONObject assessmentResult = (org.json.simple.JSONObject) response.get(placeId);
            for (String field : new String[]{"tokenId", "version", "notAfter", "currentPlace",
                    "placeId", "sequenceId", "marking", "executionTime", "workflow_start_time"}) {
                assessmentResult.remove(field);
            }
            org.json.simple.JSONObject businessResponse = new org.json.simple.JSONObject();
            businessResponse.put(getServiceResultsKey(), assessmentResult);
            return businessResponse.toJSONString();
            
        } catch (Exception e) {
            String errorJson = responseBuilder.createErrorResponse(
                getServiceResultsKey(), e.getMessage(), sequenceID, placeId);
            System.err.printf("[%s] Error: %s\n", placeId, e.getMessage());
            return errorJson;
        }
    }
    
    /**
     * Abstract methods that each service must implement
     */
    protected abstract ServiceAssessment processServiceSpecificAssessment(TokenInfo tokenInfo) 
        throws ServiceProcessingException;
    
    protected abstract String getServiceResultsKey(); // e.g., "cardiologyResults"
    
    protected abstract String getCompletionStatus();   // e.g., "CARDIAC_COMPLETE"
    
    protected abstract String[] getRequiredTables();   // SQL table creation statements
    
    protected abstract void setupServiceDatabase();    // Service-specific DB setup
    
    /**
     * Generate assessment ID using common utility
     */
    protected String generateAssessmentId(String prefix, String patientId) {
        return SequenceUtils.generateAssessmentId(prefix, patientId);
    }
    
    /**
     * Get current timestamp using common utility
     */
    protected String getCurrentTimestamp() {
        return TimeStampUtils.getCurrentTimestamp();
    }
    
    // Getters for protected access
    protected String getSequenceID() { return sequenceID; }
    protected String getPlaceId() { return placeId; }
}