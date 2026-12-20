package org.example.gtfsynq.ingest.adapter.inbound.protobuf;

import com.google.protobuf.CodedInputStream;
import com.google.protobuf.WireFormat;
import java.io.IOException;
import java.util.Objects;

/// Scans GTFS-RT entities and extracts the stable ID and entity type.
public class GtfsScanner {

    // GTFS-RT feed entity field numbers
    private static final int FIELD_FEED_ENTITY = 1;
    private static final int FIELD_TRIP_UPDATE = 3;
    private static final int FIELD_VEHICLE_POSITION = 4;
    private static final int FIELD_ALERT = 5;

    // Nested trip descriptor field numbers
    private static final int FIELD_TRIP_DESCRIPTOR = 1;
    private static final int FIELD_TRIP_ID = 1;
    private static final int FIELD_START_DATE = 3;

    // Stop time updates within a trip update. A vehicle position carries its position on the
    // same field number, so only a trip update's fields are ever counted.
    private static final int FIELD_STOP_TIME_UPDATE = 2;

    /// Represents the result of scanning a GTFS-RT entity, including the stable ID, the entity
    /// type and how many stop time updates a trip update carries.
    public record ScanResult(String id, int type, int stopTimeUpdateCount) {

        /// Whether this entity is a trip update, the only kind that carries stop time updates.
        public boolean isTripUpdate() {
            return type == FIELD_TRIP_UPDATE;
        }
    }

    /// Scans a GTFS-RT entity and returns the result, including the stable ID and
    /// entity type.
    ///
    /// @param cis the CodedInputStream to read from
    /// @return the scan result, including the stable ID and entity type
    /// @throws IOException if an error occurs while reading from the stream
    public static ScanResult scanEntity(CodedInputStream cis) throws IOException {
        // The two ids are read independently because protobuf fields may come in either order,
        // and only the caller knows which one a feed can offer.
        String entityId = null;
        String tripStableId = null;
        var entityType = -1;
        var stopTimeUpdateCount = 0;

        while (!cis.isAtEnd()) {
            var tag = cis.readTag();
            var fieldNumber = WireFormat.getTagFieldNumber(tag);

            // Switch on the field number to determine how to read the value
            switch (fieldNumber) {
                // Read the stable ID from the feed entity field
                case FIELD_FEED_ENTITY -> entityId = cis.readString();
                // A trip update also carries the stop time updates, counted for the live metrics
                case FIELD_TRIP_UPDATE -> {
                    entityType = fieldNumber;
                    var scan = scanTripMessage(cis, true);
                    tripStableId = scan.stableId();
                    stopTimeUpdateCount = scan.stopTimeUpdateCount();
                }
                case FIELD_VEHICLE_POSITION -> {
                    entityType = fieldNumber;
                    tripStableId = parseNestedTripDescriptor(cis);
                }
                // Skip the alert field, stable ID is taken from the entity itself
                case FIELD_ALERT -> {
                    entityType = fieldNumber;
                    cis.skipField(tag);
                }
                default -> cis.skipField(tag);
            }
        }

        // The trip descriptor is preferred so that a feed which renumbers its entities is still
        // deduplicated by trip. A feed may omit trip_id entirely - HSL publishes none - and has
        // only its entity id left; returning null there would skip every entity as invalid.
        return new ScanResult(tripStableId != null ? tripStableId : entityId, entityType, stopTimeUpdateCount);
    }

    /// Finds the stable ID of a GTFS-RT entity by reading the nested trip
    /// descriptor.
    ///
    /// @param cis the CodedInputStream to read from
    /// @return the stable ID of the entity, or null if not found
    /// @throws IOException if an error occurs while reading from the stream
    public static String findEntityId(CodedInputStream cis) throws IOException {
        String stableId = null;

        // Loop through the fields of the entity, looking for the trip descriptor
        while (!cis.isAtEnd()) {
            var tag = cis.readTag();
            var fieldNumber = WireFormat.getTagFieldNumber(tag);

            switch (fieldNumber) {
                case FIELD_TRIP_UPDATE, FIELD_VEHICLE_POSITION -> stableId = parseNestedTripDescriptor(cis);
                default -> cis.skipField(tag);
            }
        }

        return stableId;
    }

    /// The stable ID read from a trip update or vehicle position, and the number of stop time
    /// updates counted while reading it.
    private record TripMessageScan(String stableId, int stopTimeUpdateCount) {}

    /// Parses the nested trip descriptor and returns the stable ID.
    ///
    /// @param cis the CodedInputStream to read from
    /// @return the stable ID of the trip, or null if not found
    /// @throws IOException if an error occurs while reading from the stream
    public static String parseNestedTripDescriptor(CodedInputStream cis) throws IOException {
        return scanTripMessage(cis, false).stableId();
    }

    /// Reads one trip update or vehicle position message, returning its stable ID and, when
    /// asked, the number of stop time update fields it carries.
    ///
    /// @param cis the CodedInputStream to read from
    /// @param countStopTimeUpdates whether to count stop time updates; valid only for a trip
    ///        update, because a vehicle position carries its position on the same field number
    /// @return the stable ID and the counted stop time updates
    /// @throws IOException if an error occurs while reading from the stream
    private static TripMessageScan scanTripMessage(CodedInputStream cis, boolean countStopTimeUpdates)
            throws IOException {
        // Read the length of the trip descriptor and set the limit
        var length = cis.readRawVarint32();
        var oldLimit = cis.pushLimit(length);

        String tripId = null;
        String startDate = null;
        var stopTimeUpdateCount = 0;

        try {
            // Read the trip descriptor fields
            while (!cis.isAtEnd()) {
                var tag = cis.readTag();
                var fieldNumber = WireFormat.getTagFieldNumber(tag);

                if (fieldNumber != FIELD_TRIP_DESCRIPTOR) {
                    if (countStopTimeUpdates && fieldNumber == FIELD_STOP_TIME_UPDATE) {
                        stopTimeUpdateCount++;
                    }
                    cis.skipField(tag);
                    continue;
                }

                // Limit the read to the length of the nested trip descriptor
                var descriptorLength = cis.readRawVarint32();
                var descriptorLimit = cis.pushLimit(descriptorLength);

                try {
                    // Read the nested trip descriptor fields
                    while (!cis.isAtEnd()) {
                        var innerTag = cis.readTag();
                        var innerFieldNumber = WireFormat.getTagFieldNumber(innerTag);

                        // Switch on the inner field number to determine how to read the value
                        switch (innerFieldNumber) {
                            // Read the trip ID from the nested trip descriptor
                            case FIELD_TRIP_ID -> tripId = cis.readString();
                            // Read the start date from the nested trip descriptor
                            case FIELD_START_DATE -> startDate = cis.readString();
                            default -> cis.skipField(innerTag);
                        }
                    }
                } finally {
                    // Pop the limit to restore the stream position
                    cis.popLimit(descriptorLimit);
                }
            }
        } finally {
            // Pop the limit to restore the stream position
            cis.popLimit(oldLimit);
        }

        if (tripId == null) {
            return new TripMessageScan(null, stopTimeUpdateCount);
        }

        return new TripMessageScan(tripId + ":" + Objects.toString(startDate, ""), stopTimeUpdateCount);
    }
}
