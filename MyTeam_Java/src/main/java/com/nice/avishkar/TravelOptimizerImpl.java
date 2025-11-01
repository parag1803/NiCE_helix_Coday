package com.nice.avishkar;


import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.stream.Collectors;
import org.json.JSONArray;
import org.json.JSONObject;

public class TravelOptimizerImpl implements ITravelOptimizer {

    private boolean generateSummary;
    private static final String HF_API_URL = "https://api-inference.huggingface.co/models/mistralai/Mistral-7B-Instruct-v0.2";
    private static final String HF_API_KEY = ""; // Free tier - no key needed

    TravelOptimizerImpl(boolean generateSummary)
    {
        this.generateSummary = generateSummary;
    }

    public Map<String, OptimalTravelSchedule> getOptimalTravelOptions(ResourceInfo resourceInfo) throws IOException {
        // Parse CSV files
        List<Schedule> schedules = parseSchedules(resourceInfo.getTransportSchedulePath());
        List<CustomerRequest> requests = parseCustomerRequests(resourceInfo.getCustomerRequestPath());
        
        // Build graph
        Map<String, List<Schedule>> graph = buildGraph(schedules);
        
        // Process each request
        Map<String, OptimalTravelSchedule> result = new LinkedHashMap<>();
        for (CustomerRequest request : requests) {
            OptimalTravelSchedule optimal = findOptimalRoute(graph, request, schedules);
            result.put(request.requestId, optimal);
        }
        
        // Generate summaries if needed
        if (generateSummary) {
            for (Map.Entry<String, OptimalTravelSchedule> entry : result.entrySet()) {
                OptimalTravelSchedule schedule = entry.getValue();
                if (schedule.getRoutes() != null && !schedule.getRoutes().isEmpty()) {
                    String summary = generateAISummary(schedule);
                    schedule.setSummary(summary);
                }
            }
        }
        
        return result;
    }
    
    // Helper class for schedule data
    private static class Schedule {
        String source;
        String destination;
        String mode;
        int departureMinutes;
        int arrivalMinutes;
        int cost;
        
        Schedule(String source, String destination, String mode, 
                int departureMinutes, int arrivalMinutes, int cost) {
            this.source = source;
            this.destination = destination;
            this.mode = mode;
            this.departureMinutes = departureMinutes;
            this.arrivalMinutes = arrivalMinutes;
            this.cost = cost;
        }
    }
    
    // Helper class for customer request
    private static class CustomerRequest {
        String requestId;
        String customerName;
        String source;
        String destination;
        String criteria;
        
        CustomerRequest(String requestId, String customerName, String source, 
                       String destination, String criteria) {
            this.requestId = requestId;
            this.customerName = customerName;
            this.source = source;
            this.destination = destination;
            this.criteria = criteria;
        }
    }
    
    // Node for Dijkstra's algorithm
    private static class Node implements Comparable<Node> {
        String location;
        int currentTime; // Current arrival time at this location (in minutes)
        int startTime; // Start departure time from source (in minutes)
        int totalCost;
        int totalHops;
        List<Route> path;
        int priority; // For priority queue
        
        Node(String location, int currentTime, int startTime, int totalCost, int totalHops, List<Route> path, String criteria) {
            this.location = location;
            this.currentTime = currentTime;
            this.startTime = startTime;
            this.totalCost = totalCost;
            this.totalHops = totalHops;
            this.path = new ArrayList<>(path);
            int travelTime = calculateTravelTime(currentTime, startTime);
            this.priority = calculatePriority(criteria, travelTime, totalCost, totalHops);
        }
        
        private int calculateTravelTime(int arrivalTime, int startTime) {
            int travelTime = arrivalTime - startTime;
            if (travelTime < 0) {
                travelTime += 24 * 60;
            }
            return travelTime;
        }
        
        private int calculatePriority(String criteria, int travelTime, int cost, int hops) {
            switch (criteria.toUpperCase()) {
                case "TIME":
                    return travelTime * 1000000 + cost * 1000 + hops;
                case "COST":
                    return cost * 1000000 + travelTime * 1000 + hops;
                case "HOPS":
                    return hops * 1000000 + travelTime * 1000 + cost;
                default:
                    return travelTime * 1000000 + cost * 1000 + hops;
            }
        }
        
        @Override
        public int compareTo(Node other) {
            return Integer.compare(this.priority, other.priority);
        }
        
        // Create key for visited tracking
        String getStateKey() {
            return location + ":" + currentTime;
        }
    }
    
    private List<Schedule> parseSchedules(Path path) throws IOException {
        List<Schedule> schedules = new ArrayList<>();
        List<String> lines = Files.readAllLines(path, StandardCharsets.UTF_8);
        
        for (int i = 1; i < lines.size(); i++) {
            String line = lines.get(i).trim();
            if (line.isEmpty()) continue;
            
            String[] parts = line.split(",");
            if (parts.length < 6) continue;
            
            String source = parts[0].trim();
            String destination = parts[1].trim();
            String mode = parts[2].trim();
            int departureMinutes = timeToMinutes(parts[3].trim());
            int arrivalMinutes = timeToMinutes(parts[4].trim());
            int cost = Integer.parseInt(parts[5].trim());
            
            // Handle next day (arrival time < departure time means next day)
            if (arrivalMinutes < departureMinutes) {
                arrivalMinutes += 24 * 60;
            }
            
            schedules.add(new Schedule(source, destination, mode, departureMinutes, arrivalMinutes, cost));
        }
        
        return schedules;
    }
    
    private List<CustomerRequest> parseCustomerRequests(Path path) throws IOException {
        List<CustomerRequest> requests = new ArrayList<>();
        List<String> lines = Files.readAllLines(path, StandardCharsets.UTF_8);
        
        for (int i = 1; i < lines.size(); i++) {
            String line = lines.get(i).trim();
            if (line.isEmpty()) continue;
            
            String[] parts = line.split(",");
            if (parts.length < 5) continue;
            
            String requestId = parts[0].trim();
            String customerName = parts[1].trim();
            String source = parts[2].trim();
            String destination = parts[3].trim();
            String criteria = parts[4].trim();
            
            requests.add(new CustomerRequest(requestId, customerName, source, destination, criteria));
        }
        
        return requests;
    }
    
    private int timeToMinutes(String timeStr) {
        String[] parts = timeStr.split(":");
        int hours = Integer.parseInt(parts[0]);
        int minutes = Integer.parseInt(parts[1]);
        return hours * 60 + minutes;
    }
    
    private String minutesToTime(int minutes) {
        // Handle wrap-around (next day)
        minutes = minutes % (24 * 60);
        int hours = minutes / 60;
        int mins = minutes % 60;
        return String.format("%02d:%02d", hours, mins);
    }
    
    private Map<String, List<Schedule>> buildGraph(List<Schedule> schedules) {
        Map<String, List<Schedule>> graph = new HashMap<>();
        for (Schedule schedule : schedules) {
            graph.computeIfAbsent(schedule.source, k -> new ArrayList<>()).add(schedule);
        }
        return graph;
    }
    
    private OptimalTravelSchedule findOptimalRoute(Map<String, List<Schedule>> graph, 
                                                   CustomerRequest request, 
                                                   List<Schedule> allSchedules) {
        String source = request.source;
        String destination = request.destination;
        String criteria = request.criteria;
        
        // Handle same source and destination
        if (source.equals(destination)) {
            List<Route> emptyRoutes = new ArrayList<>();
            String summary = generateSummary ? "No routes available" : "Not generated";
            return new OptimalTravelSchedule(emptyRoutes, criteria, 0, summary);
        }
        
        // Find all possible routes starting from source
        List<Schedule> startSchedules = graph.getOrDefault(source, new ArrayList<>());
        if (startSchedules.isEmpty()) {
            List<Route> emptyRoutes = new ArrayList<>();
            String summary = generateSummary ? "No routes available" : "Not generated";
            return new OptimalTravelSchedule(emptyRoutes, criteria, 0, summary);
        }
        
        // Use modified Dijkstra's algorithm with multi-criteria optimization
        PriorityQueue<Node> pq = new PriorityQueue<>();
        Map<String, Integer> bestStates = new HashMap<>();
        Node bestSolution = null;
        int bestValue = Integer.MAX_VALUE;
        
        // Initialize with all possible starting routes
        for (Schedule startSchedule : startSchedules) {
            List<Route> initialPath = new ArrayList<>();
            Route route = new Route(startSchedule.source, startSchedule.destination, 
                                   startSchedule.mode, 
                                   minutesToTime(startSchedule.departureMinutes),
                                   minutesToTime(startSchedule.arrivalMinutes));
            initialPath.add(route);
            
            int initialTime = startSchedule.arrivalMinutes;
            int startTime = startSchedule.departureMinutes;
            int initialCost = startSchedule.cost;
            int initialHops = 1;
            
            Node initialNode = new Node(startSchedule.destination, initialTime, startTime,
                                       initialCost, initialHops, initialPath, criteria);
            pq.offer(initialNode);
        }
        
        // BFS/Dijkstra exploration
        while (!pq.isEmpty()) {
            Node current = pq.poll();
            
            // Check if we reached destination
            if (current.location.equals(destination)) {
                int value = getValueByCriteria(criteria, current);
                if (value < bestValue || 
                    (value == bestValue && isBetter(current, bestSolution, criteria))) {
                    bestValue = value;
                    bestSolution = current;
                }
                // Continue exploring - there might be better routes with same priority but better tie-breakers
                continue;
            }
            
            // Check if we've seen a better state at this location
            // Use a more sophisticated pruning: only skip if we've seen a strictly better state
            String stateKey = current.getStateKey();
            if (bestStates.containsKey(stateKey)) {
                int existingPriority = bestStates.get(stateKey);
                // Only skip if existing priority is strictly better (lower)
                if (current.priority > existingPriority) {
                    continue;
                }
            }
            // Update best state for this location+time combination
            if (!bestStates.containsKey(stateKey) || current.priority < bestStates.get(stateKey)) {
                bestStates.put(stateKey, current.priority);
            }
            
            // Explore neighbors
            List<Schedule> neighbors = graph.getOrDefault(current.location, new ArrayList<>());
            for (Schedule schedule : neighbors) {
                // Can only take route if departure time is after current arrival time
                int waitingTime = 0;
                int scheduleDeparture = schedule.departureMinutes;
                
                // Handle time wrap-around
                if (scheduleDeparture < current.currentTime) {
                    scheduleDeparture += 24 * 60;
                }
                
                if (scheduleDeparture >= current.currentTime) {
                    waitingTime = scheduleDeparture - current.currentTime;
                } else {
                    continue; // Can't take this route
                }
                
                int newArrival = schedule.arrivalMinutes;
                if (newArrival < scheduleDeparture) {
                    newArrival += 24 * 60;
                }
                
                // Create new route
                List<Route> newPath = new ArrayList<>(current.path);
                Route newRoute = new Route(schedule.source, schedule.destination,
                                          schedule.mode,
                                          minutesToTime(scheduleDeparture),
                                          minutesToTime(newArrival));
                newPath.add(newRoute);
                
                int newCost = current.totalCost + schedule.cost;
                int newHops = current.totalHops + 1;
                int newTime = newArrival; // Total arrival time
                
                Node newNode = new Node(schedule.destination, newTime, current.startTime, newCost, newHops, newPath, criteria);
                pq.offer(newNode);
            }
        }
        
        // Handle no path found
        if (bestSolution == null) {
            List<Route> emptyRoutes = new ArrayList<>();
            String summary = generateSummary ? "No routes available" : "Not generated";
            return new OptimalTravelSchedule(emptyRoutes, criteria, 0, summary);
        }
        
        // Calculate final value based on criteria
        long finalValue = getFinalValue(criteria, bestSolution, bestSolution.path.get(0).departureTime);
        
        String summary = generateSummary ? "" : "Not generated";
        OptimalTravelSchedule result = new OptimalTravelSchedule(bestSolution.path, criteria, finalValue, summary);
        return result;
    }
    
    private int getValueByCriteria(String criteria, Node node) {
        switch (criteria.toUpperCase()) {
            case "TIME":
                // Calculate total travel time
                int travelTime = node.currentTime - node.startTime;
                if (travelTime < 0) {
                    travelTime += 24 * 60;
                }
                return travelTime;
            case "COST":
                return node.totalCost;
            case "HOPS":
                return node.totalHops;
            default:
                int defaultTime = node.currentTime - node.startTime;
                if (defaultTime < 0) {
                    defaultTime += 24 * 60;
                }
                return defaultTime;
        }
    }
    
    private long getFinalValue(String criteria, Node node, String startTimeStr) {
        int startMinutes = timeToMinutes(startTimeStr);
        switch (criteria.toUpperCase()) {
            case "TIME":
                // Total travel time in minutes
                int totalTime = node.currentTime - startMinutes;
                if (totalTime < 0) totalTime += 24 * 60;
                return totalTime;
            case "COST":
                return node.totalCost;
            case "HOPS":
                return node.totalHops;
            default:
                return 0;
        }
    }
    
    private boolean isBetter(Node newNode, Node oldNode, String criteria) {
        if (oldNode == null) return true;
        
        int newTravelTime = newNode.currentTime - newNode.startTime;
        if (newTravelTime < 0) newTravelTime += 24 * 60;
        int oldTravelTime = oldNode.currentTime - oldNode.startTime;
        if (oldTravelTime < 0) oldTravelTime += 24 * 60;
        
        switch (criteria.toUpperCase()) {
            case "TIME":
                // Compare: time, then cost, then hops
                if (newTravelTime != oldTravelTime) {
                    return newTravelTime < oldTravelTime;
                }
                if (newNode.totalCost != oldNode.totalCost) {
                    return newNode.totalCost < oldNode.totalCost;
                }
                return newNode.totalHops < oldNode.totalHops;
                
            case "COST":
                // Compare: cost, then time, then hops
                if (newNode.totalCost != oldNode.totalCost) {
                    return newNode.totalCost < oldNode.totalCost;
                }
                if (newTravelTime != oldTravelTime) {
                    return newTravelTime < oldTravelTime;
                }
                return newNode.totalHops < oldNode.totalHops;
                
            case "HOPS":
                // Compare: hops, then time, then cost
                if (newNode.totalHops != oldNode.totalHops) {
                    return newNode.totalHops < oldNode.totalHops;
                }
                if (newTravelTime != oldTravelTime) {
                    return newTravelTime < oldTravelTime;
                }
                return newNode.totalCost < oldNode.totalCost;
                
            default:
                return true;
        }
    }
    
    private String generateAISummary(OptimalTravelSchedule schedule) {
        try {
            List<Route> routes = schedule.getRoutes();
            if (routes == null || routes.isEmpty()) {
                return "No routes available";
            }
            
            StringBuilder prompt = new StringBuilder();
            prompt.append("Generate a travel summary (60 words or less) for this route:\n");
            prompt.append("Criteria: ").append(schedule.getCriteria()).append("\n");
            prompt.append("Value: ").append(schedule.getValue()).append("\n");
            prompt.append("Routes:\n");
            
            for (int i = 0; i < routes.size(); i++) {
                Route r = routes.get(i);
                prompt.append((i + 1)).append(". From ").append(r.getSource())
                      .append(" to ").append(r.getDestination())
                      .append(" by ").append(r.getMode())
                      .append(", departing at ").append(r.getDepartureTime())
                      .append(" and arriving at ").append(r.getArrivalTime()).append("\n");
            }
            
            String summary = callHuggingFaceAPI(prompt.toString());
            return summary != null && !summary.isEmpty() ? summary : "Travel summary could not be generated";
        } catch (Exception e) {
            return "Travel summary could not be generated";
        }
    }
    
    private String callHuggingFaceAPI(String prompt) {
        try {
            URL url = new URL(HF_API_URL);
            HttpURLConnection conn = (HttpURLConnection) url.openConnection();
            conn.setRequestMethod("POST");
            conn.setRequestProperty("Content-Type", "application/json");
            if (!HF_API_KEY.isEmpty()) {
                conn.setRequestProperty("Authorization", "Bearer " + HF_API_KEY);
            }
            conn.setDoOutput(true);
            conn.setConnectTimeout(10000);
            conn.setReadTimeout(10000);
            
            JSONObject requestBody = new JSONObject();
            requestBody.put("inputs", prompt);
            requestBody.put("parameters", new JSONObject()
                .put("max_length", 200)
                .put("temperature", 0.7)
                .put("return_full_text", false));
            
            byte[] input = requestBody.toString().getBytes(StandardCharsets.UTF_8);
            conn.getOutputStream().write(input);
            
            int responseCode = conn.getResponseCode();
            if (responseCode == HttpURLConnection.HTTP_OK) {
                BufferedReader reader = new BufferedReader(
                    new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8));
                StringBuilder response = new StringBuilder();
                String line;
                while ((line = reader.readLine()) != null) {
                    response.append(line);
                }
                reader.close();
                
                // Parse JSON response
                JSONArray jsonArray = new JSONArray(response.toString());
                if (jsonArray.length() > 0) {
                    JSONObject firstResult = jsonArray.getJSONObject(0);
                    String generatedText = firstResult.optString("generated_text", "");
                    // Clean up and limit to 60 words
                    return limitWords(generatedText.trim(), 60);
                }
            }
        } catch (Exception e) {
            // API call failed, return default message
        }
        return "Travel summary could not be generated";
    }
    
    private String limitWords(String text, int maxWords) {
        String[] words = text.split("\\s+");
        if (words.length <= maxWords) {
            return text;
        }
        StringBuilder result = new StringBuilder();
        for (int i = 0; i < maxWords; i++) {
            if (i > 0) result.append(" ");
            result.append(words[i]);
        }
        return result.toString();
    }
}
