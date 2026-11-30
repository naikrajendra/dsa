package com.rpk.dsa;

import java.util.List;
import java.util.Map;

/**
 * This class handles the fulfillment process in a warehouse, including managing
 * inventory and processing orders.
 * It provides methods to add and remove inventory, check stock levels, and
 * fulfill customer orders.
 * 
 * Walmart fulfills an online order of M items (Map<String, Integer> orderItems)
 * from N warehouses (List<Warehouse>).
 * Each warehouse has:
 * warehouseId
 * Map<String, Integer> stock
 * double shippingCost (flat fee charged once if any item ships from this
 * warehouse)
 *
 * Write a method List<Shipment> optimizeFulfillment(Map<String, Integer>
 * orderItems, List<Warehouse> warehouses)
 * that fulfills the entire order while minimizing the number of split shipments
 * first,
 * and minimizing total shipping cost as a tie-breaker. Return an empty list if
 * the order
 * cannot be fulfilled.
 * 
 * Target Complexity: Aim for better than brute force using pruning /
 * branch-and-bound or
 * bitmask DP (assume N <= 15 and M <= 10).
 * Constraints & Edge Cases: Zero-quantity items, tie-breaking rules,
 * unfulfillable orders,
 * partial stock across warehouses.
 * 
 * WareHouseFulfillment
 */

import java.util.*;

public class MultiWarehouseOptimizer {

    public static final class Warehouse {
        private final String warehouseId;
        private final Map<String, Integer> stock;
        private final double shippingCost;

        public Warehouse(String warehouseId, Map<String, Integer> stock, double shippingCost) {
            this.warehouseId = Objects.requireNonNull(warehouseId);
            this.stock = Collections.unmodifiableMap(new HashMap<>(stock));
            this.shippingCost = shippingCost;
        }

        public String getWarehouseId() {
            return warehouseId;
        }

        public Map<String, Integer> getStock() {
            return stock;
        }

        public double getShippingCost() {
            return shippingCost;
        }
    }

    public static final class Shipment {
        private final String warehouseId;
        private final Map<String, Integer> items;
        private final double shippingCost;

        public Shipment(String warehouseId, Map<String, Integer> items, double shippingCost) {
            this.warehouseId = warehouseId;
            this.items = Collections.unmodifiableMap(new HashMap<>(items));
            this.shippingCost = shippingCost;
        }

        public String getWarehouseId() {
            return warehouseId;
        }

        public Map<String, Integer> getItems() {
            return items;
        }

        public double getShippingCost() {
            return shippingCost;
        }

        @Override
        public String toString() {
            return "Shipment{warehouse='" + warehouseId + "', items=" + items + ", cost=" + shippingCost + "}";
        }
    }

    private static final double EPSILON = 1e-9;

    private static class BestSolution {
        int minSplits = Integer.MAX_VALUE;
        double minCost = Double.POSITIVE_INFINITY;
        List<Shipment> shipments = Collections.emptyList();
    }

    public List<Shipment> optimizeFulfillment(Map<String, Integer> orderItems, List<Warehouse> warehouses) {
        if (orderItems == null || orderItems.isEmpty()) {
            return Collections.emptyList();
        }

        // 1. Normalize order: keep only items with qty > 0
        List<String> skus = new ArrayList<>();
        List<Integer> demandList = new ArrayList<>();
        for (Map.Entry<String, Integer> entry : orderItems.entrySet()) {
            if (entry.getValue() != null && entry.getValue() > 0) {
                skus.add(entry.getKey());
                demandList.add(entry.getValue());
            }
        }
        if (skus.isEmpty()) {
            return Collections.emptyList();
        }
        if (warehouses == null || warehouses.isEmpty()) {
            return Collections.emptyList();
        }

        int m = skus.size();
        int[] initialDemand = new int[m];
        for (int i = 0; i < m; i++) {
            initialDemand[i] = demandList.get(i);
        }

        // 2. Filter relevant warehouses and pre-extract stock arrays aligned to `skus`
        List<Warehouse> candidates = new ArrayList<>();
        int[] totalAvailable = new int[m];

        for (Warehouse w : warehouses) {
            boolean hasUsefulStock = false;
            for (int i = 0; i < m; i++) {
                int avail = w.getStock().getOrDefault(skus.get(i), 0);
                if (avail > 0) {
                    hasUsefulStock = true;
                    totalAvailable[i] += avail;
                }
            }
            if (hasUsefulStock) {
                candidates.add(w);
            }
        }

        // 3. Fail fast if global inventory is insufficient
        for (int i = 0; i < m; i++) {
            if (totalAvailable[i] < initialDemand[i]) {
                return Collections.emptyList();
            }
        }

        // 4. Sort warehouses: higher total fulfillable units first, then lower shipping
        // cost
        candidates.sort((a, b) -> {
            int usefulA = computeUsefulUnits(a, skus, initialDemand);
            int usefulB = computeUsefulUnits(b, skus, initialDemand);
            if (usefulA != usefulB) {
                return Integer.compare(usefulB, usefulA);
            }
            return Double.compare(a.getShippingCost(), b.getShippingCost());
        });

        int n = candidates.size();
        int[][] stockMatrix = new int[n][m];
        for (int wIdx = 0; wIdx < n; wIdx++) {
            Map<String, Integer> stockMap = candidates.get(wIdx).getStock();
            for (int sIdx = 0; sIdx < m; sIdx++) {
                stockMatrix[wIdx][sIdx] = Math.max(0, stockMap.getOrDefault(skus.get(sIdx), 0));
            }
        }

        // Precompute suffix sums of available stock for remaining-feasibility pruning
        int[][] suffixStock = new int[n + 1][m];
        for (int wIdx = n - 1; wIdx >= 0; wIdx--) {
            for (int sIdx = 0; sIdx < m; sIdx++) {
                suffixStock[wIdx][sIdx] = suffixStock[wIdx + 1][sIdx] + stockMatrix[wIdx][sIdx];
            }
        }

        BestSolution best = new BestSolution();
        backtrack(
                0,
                initialDemand,
                0.0,
                new ArrayList<>(),
                candidates,
                skus,
                stockMatrix,
                suffixStock,
                best);

        return best.shipments;
    }

    private void backtrack(
            int idx,
            int[] remainingDemand,
            double currentCost,
            List<Shipment> currentShipments,
            List<Warehouse> candidates,
            List<String> skus,
            int[][] stockMatrix,
            int[][] suffixStock,
            BestSolution best) {

        int currentSplits = currentShipments.size();

        // Pruning 1: Already worse than best found solution
        if (currentSplits > best.minSplits) {
            return;
        }
        if (currentSplits == best.minSplits && currentCost >= best.minCost - EPSILON) {
            return;
        }

        // Check if order is completely fulfilled
        boolean fulfilled = true;
        for (int rem : remainingDemand) {
            if (rem > 0) {
                fulfilled = false;
                break;
            }
        }

        if (fulfilled) {
            if (currentSplits < best.minSplits ||
                    (currentSplits == best.minSplits && currentCost < best.minCost - EPSILON)) {
                best.minSplits = currentSplits;
                best.minCost = currentCost;
                best.shipments = new ArrayList<>(currentShipments);
            }
            return;
        }

        if (idx == candidates.size()) {
            return;
        }

        // Pruning 2: Remaining warehouses do not have enough stock to satisfy remaining
        // demand
        for (int s = 0; s < remainingDemand.length; s++) {
            if (suffixStock[idx][s] < remainingDemand[s]) {
                return;
            }
        }

        // Branch A: Include warehouse `idx` (greedily take as much needed stock as
        // available)
        int m = remainingDemand.length;
        int[] nextDemand = new int[m];
        Map<String, Integer> allocatedItems = new LinkedHashMap<>();
        boolean tookAny = false;

        for (int s = 0; s < m; s++) {
            int take = Math.min(remainingDemand[s], stockMatrix[idx][s]);
            nextDemand[s] = remainingDemand[s] - take;
            if (take > 0) {
                allocatedItems.put(skus.get(s), take);
                tookAny = true;
            }
        }

        if (tookAny) {
            Warehouse w = candidates.get(idx);
            currentShipments.add(new Shipment(w.getWarehouseId(), allocatedItems, w.getShippingCost()));
            backtrack(
                    idx + 1,
                    nextDemand,
                    currentCost + w.getShippingCost(),
                    currentShipments,
                    candidates,
                    skus,
                    stockMatrix,
                    suffixStock,
                    best);
            currentShipments.remove(currentShipments.size() - 1);
        }

        // Branch B: Skip warehouse `idx`
        backtrack(
                idx + 1,
                remainingDemand,
                currentCost,
                currentShipments,
                candidates,
                skus,
                stockMatrix,
                suffixStock,
                best);
    }

    private int computeUsefulUnits(Warehouse w, List<String> skus, int[] demand) {
        int total = 0;
        for (int i = 0; i < skus.size(); i++) {
            int avail = w.getStock().getOrDefault(skus.get(i), 0);
            total += Math.min(demand[i], Math.max(0, avail));
        }
        return total;
    }

    public static void main(String[] args) {
        Map<String, Integer> order = Map.of("TV", 1, "HDMI", 2, "Soundbar", 1);

        List<Warehouse> warehouses = List.of(
                new Warehouse("W1", Map.of("TV", 1, "HDMI", 1), 15.0),
                new Warehouse("W2", Map.of("HDMI", 2, "Soundbar", 1), 12.0),
                new Warehouse("W3", Map.of("TV", 1, "HDMI", 2, "Soundbar", 1), 35.0));

        MultiWarehouseOptimizer optimizer = new MultiWarehouseOptimizer();
        // Picks W3 (1 split, $35) over W1+W2 (2 splits, $27) because minimizing splits
        // has priority
        System.out.println(optimizer.optimizeFulfillment(order, warehouses));
    }
}
