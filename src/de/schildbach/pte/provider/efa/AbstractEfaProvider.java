/*
 * Copyright the original author or authors.
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */

package de.schildbach.pte.provider.efa;

import static de.schildbach.pte.util.Preconditions.checkState;
import static java.util.Objects.requireNonNull;

import android.annotation.SuppressLint;

import java.io.IOException;
import java.io.Reader;
import java.io.Serial;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Currency;
import java.util.Date;
import java.util.EnumSet;
import java.util.GregorianCalendar;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import javax.annotation.Nullable;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.xmlpull.v1.XmlPullParser;
import org.xmlpull.v1.XmlPullParserException;
import org.xmlpull.v1.XmlPullParserFactory;

import de.schildbach.oeffi.Constants;
import de.schildbach.pte.NetworkId;
import de.schildbach.pte.dto.Departure;
import de.schildbach.pte.dto.Destination;
import de.schildbach.pte.dto.Fare;
import de.schildbach.pte.dto.Fare.Type;
import de.schildbach.pte.dto.JourneyRef;
import de.schildbach.pte.dto.Line;
import de.schildbach.pte.dto.LineDestination;
import de.schildbach.pte.dto.Location;
import de.schildbach.pte.dto.LocationType;
import de.schildbach.pte.dto.NearbyLocationsResult;
import de.schildbach.pte.dto.Point;
import de.schildbach.pte.dto.Position;
import de.schildbach.pte.dto.Product;
import de.schildbach.pte.dto.QueryDeparturesResult;
import de.schildbach.pte.dto.QueryJourneyResult;
import de.schildbach.pte.dto.QueryTripsContext;
import de.schildbach.pte.dto.QueryTripsResult;
import de.schildbach.pte.dto.ResultHeader;
import de.schildbach.pte.dto.StationDepartures;
import de.schildbach.pte.dto.Stop;
import de.schildbach.pte.dto.Style;
import de.schildbach.pte.dto.SuggestLocationsResult;
import de.schildbach.pte.dto.SuggestedLocation;
import de.schildbach.pte.dto.PTDate;
import de.schildbach.pte.dto.Trip;
import de.schildbach.pte.dto.Trip.Leg;
import de.schildbach.pte.dto.TripOptions;
import de.schildbach.pte.exception.InvalidDataException;
import de.schildbach.pte.exception.ParserException;
import de.schildbach.pte.provider.AbstractNetworkProvider;
import de.schildbach.pte.util.HttpClient;
import de.schildbach.pte.util.ParserUtils;
import de.schildbach.pte.util.XmlPullUtil;

import okhttp3.HttpUrl;

/**
 * @author Andreas Schildbach
 */
public abstract class AbstractEfaProvider extends AbstractNetworkProvider {
    protected static final String DEFAULT_DEPARTURE_MONITOR_ENDPOINT = "XSLT_DM_REQUEST";
    protected static final String DEFAULT_TRIP_ENDPOINT = "XSLT_TRIP_REQUEST2";
    protected static final String DEFAULT_STOPFINDER_ENDPOINT = "XML_STOPFINDER_REQUEST";
    protected static final String DEFAULT_COORD_ENDPOINT = "XML_COORD_REQUEST";
    protected static final String DEFAULT_TRIPSTOPTIMES_ENDPOINT = "XML_TRIPSTOPTIMES_REQUEST"; // journey default
    protected static final String DEFAULT_STOPSEQCOORD_ENDPOINT = "XML_STOPSEQCOORD_REQUEST"; // may use as alternative for journey

    protected static final String SERVER_PRODUCT = "efa";
    protected static final String COORD_FORMAT = "WGS84[DD.ddddd]";
    protected static final int COORD_FORMAT_TAIL = 7;

    protected static final Set<Capability> CAPABILITIES = Set.of(
            Capability.SUGGEST_LOCATIONS,
            Capability.NEARBY_LOCATIONS,
            Capability.DEPARTURES,
            Capability.TRIPS,
            Capability.TRIPS_VIA,
            Capability.JOURNEY,
            Capability.DIRECT_OPTION,
            Capability.BIKE_OPTION
    );

    private final HttpUrl departureMonitorEndpoint;
    private final HttpUrl tripEndpoint;
    private final HttpUrl stopFinderEndpoint;
    private final HttpUrl coordEndpoint;
    private final HttpUrl tripStopTimesEndpoint;
    private final HttpUrl stopSeqCoordEndpoint;
    private final boolean statefulTripContextSupported;

    private String language = "de";
    private boolean needsSpEncId = false;
    private boolean includeRegionId = true;
    private int reducedAnyTooManyObjFilter = 2;
    private boolean useProxFootSearch = true;
    private boolean allInterchangesAsLegs = false;
    private @Nullable String httpReferer = null;
    private @Nullable String httpRefererTrip = null;
    private boolean useRouteIndexAsTripId = true;
    private boolean useLineRestriction = true;
    private boolean useStringCoordListOutputFormat = true;
    private float fareCorrectionFactor = 1f;

    private final XmlPullParserFactory parserFactory;

    public static class SessionContext {
        private String sessionId;
        private String requestId;
    }

    private interface EfaQueryTripsContext extends QueryTripsContext {
        void setSession(final SessionContext sessionContext);
        void setTimes(final Date earliestTime, final Date latestTime);
    }

    private static class StatefulQueryTripsContext implements EfaQueryTripsContext {
        private static final long serialVersionUID = 5683979131609096441L;

        private String sessionId;
        private int requestId;

        @Override
        public void setSession(final SessionContext sessionContext) {
            this.sessionId = sessionContext.sessionId;
            final String requestId = sessionContext.requestId;
            this.requestId = requestId == null ? 1: Integer.parseInt(requestId);
        }

        @Override
        public void setTimes(final Date earliestTime, final Date latestTime) {
        }

        public String getSessionId() {
            return sessionId;
        }

        public synchronized String getNextRequestId() {
            final String id = Integer.toString(requestId);
            // requestId += 1;
            return id;
        }

        @Override
        public boolean canQueryLater() {
            return sessionId != null;
        }

        @Override
        public boolean canQueryEarlier() {
            return sessionId != null; // original PTE always returns false and comments a to-do. why?
        }

        @Override
        public String toString() {
            return getClass().getName() + "[" + sessionId + "]";
        }
    }

    public static class StatelessQueryTripsContext implements EfaQueryTripsContext {
        @Serial
        private static final long serialVersionUID = 3369508237895354567L;

        public final Location from, via, to;
        public final boolean dep;
        public final TripOptions options;
        public Date earliestTime, latestTime;

        public StatelessQueryTripsContext(
                final Location from, final @Nullable Location via, final Location to,
                final boolean dep,
                final TripOptions options) {
            this.from = from;
            this.via = via;
            this.to = to;
            this.dep = dep;
            this.options = options;
        }

        public StatelessQueryTripsContext(final StatelessQueryTripsContext other, final boolean dep) {
            this.from = other.from;
            this.via = other.via;
            this.to = other.to;
            this.dep = dep;
            this.options = other.options;
            this.earliestTime = other.earliestTime;
            this.latestTime = other.latestTime;
        }

        @Override
        public void setSession(final SessionContext sessionContext) {
        }

        @Override
        public void setTimes(final Date earliestTime, final Date latestTime) {
            this.earliestTime = earliestTime;
            this.latestTime = latestTime;
        }

        @Override
        public boolean canQueryLater() {
            return true;
        }

        @Override
        public boolean canQueryEarlier() {
            return true;
        }
    }

    protected AbstractEfaProvider(final NetworkId network, final HttpUrl apiBase) {
        this(network, true, apiBase);
    }

    protected AbstractEfaProvider(final NetworkId network, final boolean statefulTripContextSupported, final HttpUrl apiBase) {
        this(network, statefulTripContextSupported, apiBase, null, null, null, null, null, null);
    }

    protected AbstractEfaProvider(
            final NetworkId network, final boolean statefulTripContextSupported,
            final HttpUrl apiBase, final String departureMonitorEndpoint,
            final String tripEndpoint, final String stopFinderEndpoint, final String coordEndpoint,
            final String tripStopTimesEndpoint, final String stopSeqCoordEndpoint) {
        this(network, statefulTripContextSupported,
                apiBase.newBuilder()
                        .addPathSegment(departureMonitorEndpoint != null ? departureMonitorEndpoint
                                : DEFAULT_DEPARTURE_MONITOR_ENDPOINT)
                        .build(),
                apiBase.newBuilder().addPathSegment(tripEndpoint != null ? tripEndpoint : DEFAULT_TRIP_ENDPOINT)
                        .build(),
                apiBase.newBuilder()
                        .addPathSegment(stopFinderEndpoint != null ? stopFinderEndpoint : DEFAULT_STOPFINDER_ENDPOINT)
                        .build(),
                apiBase.newBuilder().addPathSegment(coordEndpoint != null ? coordEndpoint : DEFAULT_COORD_ENDPOINT)
                        .build(),
                apiBase.newBuilder()
                        .addPathSegment(tripStopTimesEndpoint != null ? tripStopTimesEndpoint : DEFAULT_TRIPSTOPTIMES_ENDPOINT)
                        .build(),
                apiBase.newBuilder()
                        .addPathSegment(stopSeqCoordEndpoint != null ? stopSeqCoordEndpoint : DEFAULT_STOPSEQCOORD_ENDPOINT)
                        .build());
    }

    private AbstractEfaProvider(
            final NetworkId network, final boolean statefulTripContextSupported,
            final HttpUrl departureMonitorEndpoint,
            final HttpUrl tripEndpoint, final HttpUrl stopFinderEndpoint, final HttpUrl coordEndpoint,
            final HttpUrl tripStopTimesEndpoint, final HttpUrl stopSeqCoordEndpoint) {
        super(network);

        try {
            parserFactory = XmlPullParserFactory.newInstance(System.getProperty(XmlPullParserFactory.PROPERTY_NAME),
                    null);
        } catch (final XmlPullParserException x) {
            throw new RuntimeException(x);
        }

        this.statefulTripContextSupported = statefulTripContextSupported;
        this.departureMonitorEndpoint = departureMonitorEndpoint;
        this.tripEndpoint = tripEndpoint;
        this.stopFinderEndpoint = stopFinderEndpoint;
        this.coordEndpoint = coordEndpoint;
        this.tripStopTimesEndpoint = tripStopTimesEndpoint;
        this.stopSeqCoordEndpoint = stopSeqCoordEndpoint;

        if (statefulTripContextSupported) {
            // help to prevent lost sessions
            httpClient.setUseHttp1_1(true);
            httpClient.setSingleLongTermConnection(true);
        }
    }

    protected AbstractEfaProvider setLanguage(final String language) {
        this.language = language;
        return this;
    }

    protected AbstractEfaProvider setHttpReferer(final String httpReferer) {
        this.httpReferer = httpReferer;
        this.httpRefererTrip = httpReferer;
        return this;
    }

    public AbstractEfaProvider setHttpRefererTrip(final String httpRefererTrip) {
        this.httpRefererTrip = httpRefererTrip;
        return this;
    }

    protected AbstractEfaProvider setIncludeRegionId(final boolean includeRegionId) {
        this.includeRegionId = includeRegionId;
        return this;
    }

    public AbstractEfaProvider setReducedAnyTooManyObjFilter(final int reducedAnyTooManyObjFilter) {
        this.reducedAnyTooManyObjFilter = reducedAnyTooManyObjFilter;
        return this;
    }

    protected AbstractEfaProvider setUseProxFootSearch(final boolean useProxFootSearch) {
        this.useProxFootSearch = useProxFootSearch;
        return this;
    }

    public AbstractEfaProvider setAllInterchangesAsLegs(final boolean allInterchangesAsLegs) {
        this.allInterchangesAsLegs = allInterchangesAsLegs;
        return this;
    }

    protected AbstractEfaProvider setUseRouteIndexAsTripId(final boolean useRouteIndexAsTripId) {
        this.useRouteIndexAsTripId = useRouteIndexAsTripId;
        return this;
    }

    protected AbstractEfaProvider setUseLineRestriction(final boolean useLineRestriction) {
        this.useLineRestriction = useLineRestriction;
        return this;
    }

    protected AbstractEfaProvider setUseStringCoordListOutputFormat(final boolean useStringCoordListOutputFormat) {
        this.useStringCoordListOutputFormat = useStringCoordListOutputFormat;
        return this;
    }

    protected AbstractEfaProvider setNeedsSpEncId(final boolean needsSpEncId) {
        this.needsSpEncId = needsSpEncId;
        return this;
    }

    protected AbstractEfaProvider setFareCorrectionFactor(final float fareCorrectionFactor) {
        this.fareCorrectionFactor = fareCorrectionFactor;
        return this;
    }

    @Override
    protected Set<Capability> getCapabilities() {
        return CAPABILITIES;
    }

    private void appendCommonRequestParams(final HttpUrl.Builder url, final String outputFormat, final boolean stateless) {
        url.addEncodedQueryParameter("outputFormat", outputFormat);
        url.addEncodedQueryParameter("language", language != null ? language : userInterfaceLanguage);
        url.addEncodedQueryParameter("stateless", stateless ? "1" : "0");
        url.addEncodedQueryParameter("coordOutputFormat", COORD_FORMAT);
        url.addEncodedQueryParameter("coordOutputFormatTail", Integer.toString(COORD_FORMAT_TAIL));
    }

    protected SuggestLocationsResult jsonStopfinderRequest(final CharSequence constraint,
            final @Nullable Set<LocationType> types, final int maxLocations) throws IOException {
        final HttpUrl.Builder url = stopFinderEndpoint.newBuilder();
        appendStopfinderRequestParameters(url, constraint, "JSON", types, maxLocations);
        final CharSequence page = httpClient.get(url.build());
        final ResultHeader header = new ResultHeader(network, SERVER_PRODUCT);

        try {
            final List<SuggestedLocation> locations = new ArrayList<>();
            final JSONObject head = new JSONObject(page.toString());
            final JSONObject stopFinder = head.optJSONObject("stopFinder");
            if (stopFinder != null) {
                final JSONArray messages = stopFinder.optJSONArray("message");
                if (messages != null) {
                    final SuggestLocationsResult.Status status = parseJsonMessages(messages);
                    if (status != null)
                        return new SuggestLocationsResult(header, status);
                }

                final JSONObject points = stopFinder.optJSONObject("points");
                if (points != null) {
                    final JSONObject point = points.getJSONObject("point");
                    final SuggestedLocation location = parseJsonPoint(point);
                    locations.add(location);
                }

                final JSONArray pointsArray = stopFinder.optJSONArray("points");
                if (pointsArray != null) {
                    final int nPoints = pointsArray.length();
                    for (int i = 0; i < nPoints; i++) {
                        final JSONObject point = pointsArray.optJSONObject(i);
                        final SuggestedLocation location = parseJsonPoint(point);
                        locations.add(location);
                    }
                }
            } else {
                final JSONArray messages = head.optJSONArray("message");
                if (messages != null) {
                    final SuggestLocationsResult.Status status = parseJsonMessages(messages);
                    if (status != null)
                        return new SuggestLocationsResult(header, status);
                }

                final JSONArray pointsArray = head.optJSONArray("stopFinder");
                if (pointsArray != null) {
                    final int nPoints = pointsArray.length();
                    for (int i = 0; i < nPoints; i++) {
                        final JSONObject point = pointsArray.optJSONObject(i);
                        final SuggestedLocation location = parseJsonPoint(point);
                        locations.add(location);
                    }
                }
            }

            return new SuggestLocationsResult(header, locations);
        } catch (final JSONException x) {
            throw new ParserException("cannot parse: '" + page + "' on " + url, x);
        }
    }

    private SuggestLocationsResult.Status parseJsonMessages(final JSONArray messages) throws JSONException {
        final int messagesSize = messages.length();
        for (int i = 0; i < messagesSize; i++) {
            final JSONObject message = messages.optJSONObject(i);
            final String messageName = message.getString("name");
            final String messageValue = message.getString("value");
            if ("code".equals(messageName) && !"-8010".equals(messageValue) && !"-8011".equals(messageValue))
                return SuggestLocationsResult.Status.SERVICE_DOWN;
        }
        return null;
    }

    private SuggestedLocation parseJsonPoint(final JSONObject point) throws ParserException, JSONException {
        String type = point.getString("type");
        if ("any".equals(type))
            type = point.getString("anyType");
        final String stateless = point.getString("stateless");
        final String name = normalizeLocationName(point.optString("name"));
        final String object = normalizeLocationName(point.optString("object"));
        final String postcode = point.optString("postcode");
        final int quality = point.getInt("quality");
        final Set<Product> products = parseProductList(point.optString("modes"));
        final JSONObject ref = point.getJSONObject("ref");
        final String id = ref.getString("id");
        String place = ref.optString("place", null);
        if (place != null && place.isEmpty())
            place = null;
        final Point coord = parseCoord(ref.optString("coords", null));

        final Location location;
        if ("stop".equals(type)) {
            if (!stateless.startsWith(id))
                throw new InvalidDataException("id mismatch: '" + id + "' vs '" + stateless + "'");
            location = new Location(LocationType.STATION, id, coord, place, object, products);
        } else if ("poi".equals(type)) {
            location = new Location(LocationType.POI, stateless, coord, place, object);
        } else if ("crossing".equals(type)) {
            location = new Location(LocationType.ADDRESS, stateless, coord, place, object);
        } else if ("street".equals(type) || "address".equals(type) || "singlehouse".equals(type)
                || "buildingname".equals(type) || "loc".equals(type)) {
            location = new Location(LocationType.ADDRESS, stateless, coord, place, name);
        } else if ("postcode".equals(type)) {
            location = new Location(LocationType.ADDRESS, stateless, coord, place, postcode);
        } else {
            throw new InvalidDataException("unknown type: " + type);
        }

        return new SuggestedLocation(location, quality);
    }

    protected void appendStopfinderRequestParameters(final HttpUrl.Builder url, final CharSequence constraint,
            final String outputFormat, final @Nullable Set<LocationType> types, final int maxLocations) {
        appendCommonRequestParams(url, outputFormat, true);
        url.addEncodedQueryParameter("locationServerActive", "1");
        if (includeRegionId)
            url.addEncodedQueryParameter("regionID_sf", "1"); // prefer own region
        url.addEncodedQueryParameter("type_sf", "any");
        url.addEncodedQueryParameter("name_sf", ParserUtils.urlEncode(constraint.toString(), requestUrlEncoding));
        if (needsSpEncId)
            url.addEncodedQueryParameter("SpEncId", "0");
        int filter = 0;
        if (types == null || types.contains(LocationType.STATION))
            filter += 2; // stop
        if (types == null || types.contains(LocationType.POI))
            filter += 32; // poi
        if (types == null || types.contains(LocationType.ADDRESS))
            filter += 4 + 8 + 16 + 64; // street + address + crossing + postcode
        url.addEncodedQueryParameter("anyObjFilter_sf", Integer.toString(filter));
        url.addEncodedQueryParameter("reducedAnyPostcodeObjFilter_sf", "64");
        url.addEncodedQueryParameter("reducedAnyTooManyObjFilter_sf", Integer.toString(reducedAnyTooManyObjFilter));
        url.addEncodedQueryParameter("useHouseNumberList", "true");
        if (maxLocations > 0)
            url.addEncodedQueryParameter("anyMaxSizeHitList", Integer.toString(maxLocations));
    }

    protected SuggestLocationsResult mobileStopfinderRequest(final CharSequence constraint,
            final @Nullable Set<LocationType> types, final int maxLocations) throws IOException {
        final HttpUrl.Builder url = stopFinderEndpoint.newBuilder();
        appendStopfinderRequestParameters(url, constraint, "XML", types, maxLocations);
        final AtomicReference<SuggestLocationsResult> result = new AtomicReference<>();

        final HttpClient.Callback callback = (bodyPeek, body) -> {
            try {
                final XmlPullParser pp = parserFactory.newPullParser();
                pp.setInput(body.charStream());
                final ResultHeader header = enterEfa(pp, null);
                XmlPullUtil.optSkip(pp, "ers");

                final List<SuggestedLocation> locations = new ArrayList<>();
                XmlPullUtil.require(pp, "sf");
                if (XmlPullUtil.optEnter(pp, "sf")) {
                    while (XmlPullUtil.optEnter(pp, "p")) {
                        final String name = normalizeLocationName(XmlPullUtil.valueTag(pp, "n"));
                        final String u = XmlPullUtil.valueTag(pp, "u");
                        if (!"sf".equals(u))
                            throw new InvalidDataException("unknown usage: " + u);
                        final String ty = XmlPullUtil.valueTag(pp, "ty");
                        final LocationType type;
                        if ("stop".equals(ty))
                            type = LocationType.STATION;
                        else if ("poi".equals(ty))
                            type = LocationType.POI;
                        else if ("loc".equals(ty))
                            type = LocationType.COORD;
                        else if ("street".equals(ty))
                            type = LocationType.ADDRESS;
                        else if ("singlehouse".equals(ty))
                            type = LocationType.ADDRESS;
                        else
                            throw new InvalidDataException("unknown type: " + ty);

                        XmlPullUtil.enter(pp, "r");

                        final String id = XmlPullUtil.valueTag(pp, "id");
                        XmlPullUtil.optValueTag(pp, "gid", null);
                        final String stateless = XmlPullUtil.valueTag(pp, "stateless");
                        XmlPullUtil.valueTag(pp, "omc");
                        final String place = normalizeLocationName(XmlPullUtil.optValueTag(pp, "pc", null));
                        XmlPullUtil.valueTag(pp, "pid");
                        final Point coord = parseCoord(XmlPullUtil.optValueTag(pp, "c", null));

                        XmlPullUtil.skipExit(pp, "r");

                        final String qal = XmlPullUtil.optValueTag(pp, "qal", null);
                        final int quality = qal != null ? Integer.parseInt(qal) : 0;

                        XmlPullUtil.skipExit(pp, "p");

                        final Location location = new Location(type, type == LocationType.STATION ? id : stateless,
                                coord, place, name);
                        final SuggestedLocation locationAndQuality = new SuggestedLocation(location, quality);
                        locations.add(locationAndQuality);
                    }

                    XmlPullUtil.skipExit(pp, "sf");
                }

                result.set(new SuggestLocationsResult(header, locations));
            } catch (final XmlPullParserException | ParserException x) {
                throw new ParserException("cannot parse xml: " + bodyPeek, x);
            }
        };

        httpClient.getInputStream(callback, url.build(), httpReferer);

        return result.get();
    }

    private void appendCoordRequestParameters(
            final HttpUrl.Builder url, final Set<LocationType> types,
            final Point coord, final int maxDistance, final int maxLocations
    ) throws ParserException {
        appendCommonRequestParams(url, "XML", true);
        url.addEncodedQueryParameter("coord", ParserUtils.urlEncode(String.format(Locale.ENGLISH, "%.7f:%.7f:%s",
                coord.getLonAsDouble(), coord.getLatAsDouble(), COORD_FORMAT), requestUrlEncoding));
        url.addEncodedQueryParameter("coordListOutputFormat", useStringCoordListOutputFormat ? "string" : "list");
        url.addEncodedQueryParameter("max", Integer.toString(maxLocations != 0 ? maxLocations : 50));
        url.addEncodedQueryParameter("inclFilter", "1");
        int i = 1;
        for (final LocationType type : types) {
            url.addEncodedQueryParameter("radius_" + i, Integer.toString(maxDistance != 0 ? maxDistance : 1320));
            if (type == LocationType.STATION)
                url.addEncodedQueryParameter("type_" + i, "STOP");
            else if (type == LocationType.POI)
                url.addEncodedQueryParameter("type_" + i, "POI_POINT");
            else
                throw new InvalidDataException("cannot handle location type: " + type);
            i++;
        }
    }

    protected NearbyLocationsResult xmlCoordRequest(final Set<LocationType> types, final Point coord,
            final int maxDistance, final int maxStations) throws IOException {
        final HttpUrl.Builder url = coordEndpoint.newBuilder();
        appendCoordRequestParameters(url, types, coord, maxDistance, maxStations);
        final AtomicReference<NearbyLocationsResult> result = new AtomicReference<>();

        final HttpClient.Callback callback = (bodyPeek, body) -> {
            try {
                final XmlPullParser pp = parserFactory.newPullParser();
                final Reader reader = body.charStream();

//                final java.io.BufferedReader bufferedReader = new java.io.BufferedReader(reader);
//                bufferedReader.mark(1000000);
//                String s;
//                final StringBuilder b = new StringBuilder();
//                while ((s = bufferedReader.readLine()) != null) b.append(s);
//                s = b.toString();
//                bufferedReader.reset();
//                pp.setInput(bufferedReader);
                pp.setInput(reader);

                final ResultHeader header = enterItdRequest(pp, null);

                XmlPullUtil.enter(pp, "itdCoordInfoRequest");

                XmlPullUtil.enter(pp, "itdCoordInfo");

                XmlPullUtil.optSkip(pp, "coordInfoRequest");

                final List<Location> locations = new ArrayList<>();

                if (XmlPullUtil.optEnter(pp, "coordInfoItemList")) {
                    while (XmlPullUtil.test(pp, "coordInfoItem")) {
                        final String type = XmlPullUtil.attr(pp, "type");
                        final LocationType locationType;
                        if ("STOP".equals(type))
                            locationType = LocationType.STATION;
                        else if ("POI_POINT".equals(type))
                            locationType = LocationType.POI;
                        else
                            throw new InvalidDataException("unknown type: " + type);

                        String id = XmlPullUtil.optAttr(pp, "stateless", null);
                        if (id == null)
                            id = XmlPullUtil.attr(pp, "id");

                        final String name = normalizeLocationName(XmlPullUtil.optAttr(pp, "name", null));
                        final String place = normalizeLocationName(XmlPullUtil.optAttr(pp, "locality", null));

                        XmlPullUtil.enter(pp, "coordInfoItem");

                        // FIXME this is always only one coordinate
                        final List<Point> path = processItdPathCoordinates(pp);
                        if (path != null) {
                            final Point coord1 = path.get(0);

                            Set<Product> products = null;
                            if (XmlPullUtil.optEnter(pp, "genAttrList")) {
                                while (XmlPullUtil.optEnter(pp, "genAttrElem")) {
                                    final String attrName = XmlPullUtil.valueTag(pp, "name");
                                    final String attrValue = XmlPullUtil.valueTag(pp, "value");
                                    XmlPullUtil.skipExit(pp, "genAttrElem");

//                                    if ("STOP_MAJOR_MEANS".equals(attrName)) {
//                                        products = EnumSet.noneOf(Product.class);
//                                        final Product product = majorMeansToProduct(Integer.parseInt(attrValue));
//                                        if (product != null)
//                                            products.add(product);
//                                    }

                                    if ("STOP_MOT_LIST".equals(attrName)) {
                                        if (locationType == LocationType.STATION)
                                            products = parseProductList(attrValue);
                                    }
                                }
                                XmlPullUtil.skipExit(pp, "genAttrList");
                            }

                            if (name != null)
                                locations.add(new Location(locationType, id, coord1, place, name, products));
                        }

                        XmlPullUtil.skipExit(pp, "coordInfoItem");
                    }

                    XmlPullUtil.skipExit(pp, "coordInfoItemList");
                }

                result.set(new NearbyLocationsResult(header, locations));
            } catch (final XmlPullParserException | ParserException x) {
                throw new ParserException("cannot parse xml: " + bodyPeek, x);
            }
        };

        httpClient.getInputStream(callback, url.build(), httpReferer);

        return result.get();
    }

    protected NearbyLocationsResult mobileCoordRequest(
            final Set<LocationType> types, final Point coord,
            final int maxDistance, final int maxStations,
            final Set<Product> reqProducts) throws IOException {
        final HttpUrl.Builder url = coordEndpoint.newBuilder();
        appendCoordRequestParameters(url, types, coord, maxDistance, maxStations);
        appendProductParameters(url, reqProducts);
        final AtomicReference<NearbyLocationsResult> result = new AtomicReference<>();

        final HttpClient.Callback callback = (bodyPeek, body) -> {
            try {
                final XmlPullParser pp = parserFactory.newPullParser();
                pp.setInput(body.charStream());
                final ResultHeader header = enterEfa(pp, null);

                XmlPullUtil.enter(pp, "ci");

                XmlPullUtil.enter(pp, "request");
                XmlPullUtil.skipExit(pp, "request");

                final List<Location> stations = new ArrayList<>();

                if (XmlPullUtil.optEnter(pp, "pis")) {
                    while (XmlPullUtil.optEnter(pp, "pi")) {
                        final String name = normalizeLocationName(XmlPullUtil.optValueTag(pp, "de", null));
                        final String type = XmlPullUtil.valueTag(pp, "ty");
                        final LocationType locationType;
                        if ("STOP".equals(type))
                            locationType = LocationType.STATION;
                        else if ("POI_POINT".equals(type))
                            locationType = LocationType.POI;
                        else
                            throw new InvalidDataException("unknown type: " + type);

                        final String id = XmlPullUtil.valueTag(pp, "id");
                        XmlPullUtil.valueTag(pp, "omc");
                        XmlPullUtil.optValueTag(pp, "pid", null);
                        final String place = normalizeLocationName(XmlPullUtil.optValueTag(pp, "locality", null));
                        XmlPullUtil.valueTag(pp, "layer");
                        XmlPullUtil.valueTag(pp, "gisID");
                        XmlPullUtil.valueTag(pp, "ds");
                        final String stateless = XmlPullUtil.valueTag(pp, "stateless");
                        final String locationId = locationType == LocationType.STATION ? id : stateless;
                        final Point coord1 = parseCoord(XmlPullUtil.valueTag(pp, "c"));

                        Set<Product> products = null;
                        if (XmlPullUtil.optEnter(pp, "attrs")) {
                            while (XmlPullUtil.optEnter(pp, "attr")) {
                                final String attrName = XmlPullUtil.valueTag(pp, "n");
                                final String attrValue = XmlPullUtil.valueTag(pp, "v");
                                XmlPullUtil.skipExit(pp, "attr");

//                                if ("STOP_MAJOR_MEANS".equals(attrName)) {
//                                    products = EnumSet.noneOf(Product.class);
//                                    final Product product = majorMeansToProduct(Integer.parseInt(attrValue));
//                                    if (product != null)
//                                        products.add(product);
//                                }

                                if ("STOP_MOT_LIST".equals(attrName)) {
                                    if (locationType == LocationType.STATION)
                                        products = parseProductList(attrValue);
                                }
                            }
                            XmlPullUtil.skipExit(pp, "attrs");
                        }

                        final Location location;
                        if (name != null)
                            location = new Location(locationType, locationId, coord1, place, name, products);
                        else
                            location = new Location(locationType, locationId, coord1, null, place, products);
                        stations.add(location);

                        XmlPullUtil.skipExit(pp, "pi");
                    }

                    XmlPullUtil.skipExit(pp, "pis");
                }

                XmlPullUtil.skipExit(pp, "ci");

                result.set(new NearbyLocationsResult(header, stations));
            } catch (final XmlPullParserException | ParserException x) {
                throw new ParserException("cannot parse xml: " + bodyPeek, x);
            }
        };

        httpClient.getInputStream(callback, url.build(), httpReferer);

        return result.get();
    }

    @Override
    public SuggestLocationsResult suggestLocations(final CharSequence constraint,
            final @Nullable Set<LocationType> types, final int maxLocations) throws IOException {
        return jsonStopfinderRequest(constraint, types, maxLocations);
    }

    private interface ProcessItdOdvCallback {
        void location(String nameState, Location location, int matchQuality) throws ParserException;
    }

    private String processItdOdv(final XmlPullParser pp, final String expectedUsage,
            final ProcessItdOdvCallback callback) throws XmlPullParserException, IOException {
        XmlPullUtil.require(pp, "itdOdv");

        final String usage = XmlPullUtil.attr(pp, "usage");
        if (expectedUsage != null && !usage.equals(expectedUsage))
            throw new InvalidDataException("expecting <itdOdv usage=\"" + expectedUsage + "\" />");

        final String type = XmlPullUtil.attr(pp, "type");

        XmlPullUtil.enter(pp, "itdOdv");

        final String place = processItdOdvPlace(pp);

        XmlPullUtil.require(pp, "itdOdvName");
        final String nameState = XmlPullUtil.attr(pp, "state");
        XmlPullUtil.enter(pp, "itdOdvName");

        XmlPullUtil.optSkip(pp, "itdMessage");

        if ("identified".equals(nameState)) {
            final Location location = processOdvNameElem(pp, type, place);
            if (location != null)
                callback.location(nameState, location, Integer.MAX_VALUE);
        } else if ("list".equals(nameState)) {
            while (XmlPullUtil.test(pp, "odvNameElem")) {
                final int matchQuality = XmlPullUtil.intAttr(pp, "matchQuality");
                final Location location = processOdvNameElem(pp, type, place);
                if (location != null)
                    callback.location(nameState, location, matchQuality);
            }
        } else if ("notidentified".equals(nameState) || "empty".equals(nameState)) {
            XmlPullUtil.optSkip(pp, "odvNameElem");
        } else {
            throw new ParserException("cannot handle nameState '" + nameState + "'");
        }

        XmlPullUtil.optSkipMultiple(pp, "infoLink");
        XmlPullUtil.optSkip(pp, "itdMapItemList");
        XmlPullUtil.optSkip(pp, "odvNameInput");

        XmlPullUtil.exit(pp, "itdOdvName");

        XmlPullUtil.optSkip(pp, "odvInfoList");

        XmlPullUtil.optSkip(pp, "itdPoiHierarchyRoot");

        if (XmlPullUtil.optEnter(pp, "itdOdvAssignedStops")) {
            while (XmlPullUtil.test(pp, "itdOdvAssignedStop")) {
                final Location stop = processItdOdvAssignedStop(pp);

                if (stop != null)
                    callback.location("assigned", stop, 0);
            }

            XmlPullUtil.exit(pp, "itdOdvAssignedStops");
        }

        XmlPullUtil.optSkip(pp, "itdServingModes");

        XmlPullUtil.optSkip(pp, "genAttrList");

        XmlPullUtil.exit(pp, "itdOdv");

        return nameState;
    }

    private String processItdOdvPlace(final XmlPullParser pp) throws XmlPullParserException, IOException {
        XmlPullUtil.require(pp, "itdOdvPlace");

        final String placeState = XmlPullUtil.attr(pp, "state");

        XmlPullUtil.enter(pp, "itdOdvPlace");
        String place = null;
        if ("identified".equals(placeState)) {
            if (XmlPullUtil.test(pp, "odvPlaceElem"))
                place = normalizeLocationName(XmlPullUtil.valueTag(pp, "odvPlaceElem"));
        }
        XmlPullUtil.skipExit(pp, "itdOdvPlace");

        return place;
    }

    private Location processOdvNameElem(final XmlPullParser pp, String type, final String defaultPlace)
            throws XmlPullParserException, IOException {
        XmlPullUtil.require(pp, "odvNameElem");

        if ("any".equals(type))
            type = XmlPullUtil.attr(pp, "anyType");
        final String id = XmlPullUtil.optAttr(pp, "id", null);
        final String stateless = XmlPullUtil.attr(pp, "stateless");
        final String locality = normalizeLocationName(XmlPullUtil.optAttr(pp, "locality", null));
        final String objectName = normalizeLocationName(XmlPullUtil.optAttr(pp, "objectName", null));
        final String buildingName = XmlPullUtil.optAttr(pp, "buildingName", null);
        final String buildingNumber = XmlPullUtil.optAttr(pp, "buildingNumber", null);
        final String postCode = XmlPullUtil.optAttr(pp, "postCode", null);
        final String streetName = XmlPullUtil.optAttr(pp, "streetName", null);
        final Point coord = processCoordAttr(pp);

        final String nameElem;
        if (XmlPullUtil.optEnter(pp, "odvNameElem")) {
            XmlPullUtil.optSkip(pp, "itdMapItemList");
            if (pp.getEventType() == XmlPullParser.TEXT) {
                nameElem = normalizeLocationName(pp.getText());
                pp.next();
            } else {
                nameElem = null;
            }
            XmlPullUtil.exit(pp, "odvNameElem");
        } else {
            nameElem = null;
        }

        if ("stop".equals(type)) {
            if (id != null && !stateless.startsWith(id))
                throw new InvalidDataException("id mismatch: '" + id + "' vs '" + stateless + "'");
            return new Location(LocationType.STATION, id != null ? id : stateless, coord,
                    locality != null ? locality : defaultPlace, objectName != null ? objectName : nameElem);
        } else if ("poi".equals(type)) {
            return new Location(LocationType.POI, stateless, coord, locality != null ? locality : defaultPlace,
                    objectName != null ? objectName : nameElem);
        } else if ("loc".equals(type)) {
            if (locality != null) {
                return new Location(LocationType.ADDRESS, stateless, coord, null, locality);
            } else if (nameElem != null) {
                return new Location(LocationType.ADDRESS, stateless, coord, null, nameElem);
            } else if (coord != null) {
                return new Location(LocationType.COORD, stateless, coord, null, null);
            } else {
                throw new InvalidDataException("not enough data for type/anyType: " + type);
            }
        } else if ("address".equals(type) || "singlehouse".equals(type)) {
            return new Location(LocationType.ADDRESS, stateless, coord, locality != null ? locality : defaultPlace,
                    objectName + (buildingNumber != null ? " " + buildingNumber : ""));
        } else if ("street".equals(type) || "crossing".equals(type)) {
            return new Location(LocationType.ADDRESS, stateless, coord, locality != null ? locality : defaultPlace,
                    objectName != null ? objectName : nameElem);
        } else if ("postcode".equals(type)) {
            return new Location(LocationType.ADDRESS, stateless, coord, locality != null ? locality : defaultPlace,
                    postCode);
        } else if ("buildingname".equals(type)) {
            return new Location(LocationType.ADDRESS, stateless, coord, locality != null ? locality : defaultPlace,
                    buildingName != null ? buildingName : streetName);
        } else if ("coord".equals(type)) {
            return new Location(LocationType.ADDRESS, stateless, coord, defaultPlace, nameElem);
        } else {
            throw new InvalidDataException("unknown type/anyType: " + type);
        }
    }

    private Location processItdOdvAssignedStop(final XmlPullParser pp) throws XmlPullParserException, IOException {
        final String id = XmlPullUtil.attr(pp, "stopID");
        final Point coord = processCoordAttr(pp);
        final String place = normalizeLocationName(XmlPullUtil.optAttr(pp, "place", null));
        final String name = normalizeLocationName(XmlPullUtil.optValueTag(pp, "itdOdvAssignedStop", null));

        if (name != null)
            return new Location(LocationType.STATION, id, coord, place, name);
        else
            return null;
    }

    @Override
    public NearbyLocationsResult queryNearbyLocations(
            final Set<LocationType> types,
            final Location location,
            final EquivalentStationsMode equivsMode,
            final int maxDistance,
            final int maxLocations,
            final Set<Product> products) throws IOException {
        if (location.hasCoord())
            return xmlCoordRequest(types, location.coord, maxDistance, maxLocations);

        if (location.type != LocationType.STATION)
            throw new InvalidDataException("cannot handle: " + location.type);

        if (!location.hasId())
            throw new InvalidDataException("at least one of stationId or lat/lon must be given");

        return nearbyStationsRequest(location.id, maxLocations, products);
    }

    protected NearbyLocationsResult queryNearbyLocationsMobile(
            final Set<LocationType> types,
            final Location location,
            final EquivalentStationsMode equivsMode,
            final int maxDistance,
            final int maxLocations,
            final Set<Product> products) throws IOException {
        if (location.hasCoord())
            return mobileCoordRequest(types, location.coord, maxDistance, maxLocations, products);

        if (location.type != LocationType.STATION)
            throw new IllegalArgumentException("cannot handle: " + location.type);

        throw new IllegalArgumentException("station"); // TODO
    }

    private NearbyLocationsResult nearbyStationsRequest(
            final String stationId, final int maxLocations,
            final Set<Product> products) throws IOException {
        final HttpUrl.Builder url = departureMonitorEndpoint.newBuilder();
        appendCommonRequestParams(url, "XML", true);
        url.addEncodedQueryParameter("type_dm", "stop");
        url.addEncodedQueryParameter("name_dm",
                ParserUtils.urlEncode(normalizeStationId(stationId), requestUrlEncoding));
        url.addEncodedQueryParameter("itOptionsActive", "1");
        url.addEncodedQueryParameter("ptOptionsActive", "1");
        if (useProxFootSearch) { // walk if it makes journeys quicker
            url.addEncodedQueryParameter("useProxFootSearch", "1");
            url.addEncodedQueryParameter("useProxFootSearchOrigin", "1");
            url.addEncodedQueryParameter("useProxFootSearchDestination", "1");
        }
        url.addEncodedQueryParameter("mergeDep", "1");
        url.addEncodedQueryParameter("useAllStops", "1");
        url.addEncodedQueryParameter("mode", "direct");
        appendProductParameters(url, products);
        final AtomicReference<NearbyLocationsResult> result = new AtomicReference<>();

        httpClient.getInputStream((bodyPeek, body) -> {
            try {
                final XmlPullParser pp = parserFactory.newPullParser();
                final Reader reader = body.charStream();

//                final java.io.BufferedReader bufferedReader = new java.io.BufferedReader(reader);
//                bufferedReader.mark(1000000);
//                String s;
//                final StringBuilder b = new StringBuilder();
//                while ((s = bufferedReader.readLine()) != null) b.append(s);
//                s = b.toString();
//                bufferedReader.reset();
//                pp.setInput(bufferedReader);
                pp.setInput(reader);

                final ResultHeader header = enterItdRequest(pp, null);

                XmlPullUtil.enter(pp, "itdDepartureMonitorRequest");

                final AtomicReference<Location> ownStation = new AtomicReference<>();
                final List<Location> stations = new ArrayList<>();

                final String nameState = processItdOdv(pp, "dm", (nameState1, location, matchQuality) -> {
                    if (location.type == LocationType.STATION) {
                        if ("identified".equals(nameState1)) ownStation.set(location);
                        else if ("assigned".equals(nameState1)) stations.add(location);
                    } else {
                        throw new InvalidDataException("cannot handle: " + location.type);
                    }
                });

                if ("notidentified".equals(nameState)) {
                    result.set(new NearbyLocationsResult(header, NearbyLocationsResult.Status.INVALID_ID));
                    return;
                }

                if (ownStation.get() != null && !stations.contains(ownStation.get()))
                    stations.add(ownStation.get());

                if (maxLocations == 0 || maxLocations >= stations.size())
                    result.set(new NearbyLocationsResult(header, stations));
                else
                    result.set(new NearbyLocationsResult(header, stations.subList(0, maxLocations)));
            } catch (final XmlPullParserException | ParserException x) {
                throw new ParserException("cannot parse xml: " + bodyPeek, x);
            }
        }, url.build(), httpReferer);

        return result.get();
    }

    private static final Pattern P_LINE_RE = Pattern.compile("RE ?\\d+[ab]?");
    private static final Pattern P_LINE_RB = Pattern.compile("RB ?\\d+[abc]?");
    private static final Pattern P_LINE_R = Pattern.compile("R ?\\d+");
    private static final Pattern P_LINE_IRE = Pattern.compile("IRE\\d+[ab]?");
    private static final Pattern P_LINE_MEX = Pattern.compile("ME?X ?\\d+[abc]?");
    private static final Pattern P_LINE_S = Pattern.compile("S ?\\d+");
    private static final Pattern P_LINE_S_DB = Pattern.compile("(S\\d+) \\((?:DB Regio AG)\\)");
    private static final Pattern P_LINE_NUMBER = Pattern.compile("\\d+");

    protected Line parseLine(
            final @Nullable String id, final @Nullable String operator, final @Nullable String mot,
            @Nullable final String symbol, final @Nullable String name, final @Nullable String longName,
            final @Nullable String trainType, final @Nullable String trainNum, final @Nullable String trainName
    ) throws ParserException {
        final String trainNumStr = Objects.toString(trainNum, "");
        if (mot == null) {
            if (trainName != null) {
                final String str = Objects.toString(name, "");
                if (trainName.equals("S-Bahn"))
                    return newLine(id, operator, Product.SUBURBAN_TRAIN, str);
                if (trainName.equals("U-Bahn"))
                    return newLine(id, operator, Product.SUBWAY, str);
                if (trainName.equals("Straßenbahn"))
                    return newLine(id, operator, Product.TRAM, str);
                if (trainName.equals("Badner Bahn"))
                    return newLine(id, operator, Product.TRAM, str);
                if (trainName.equals("Stadtbus"))
                    return newLine(id, operator, Product.BUS, str);
                if (trainName.equals("Citybus"))
                    return newLine(id, operator, Product.BUS, str);
                if (trainName.equals("Regionalbus"))
                    return newLine(id, operator, Product.BUS, str);
                if (trainName.equals("ÖBB-Postbus"))
                    return newLine(id, operator, Product.BUS, str);
                if (trainName.equals("Autobus"))
                    return newLine(id, operator, Product.BUS, str);
                if (trainName.equals("Discobus"))
                    return newLine(id, operator, Product.BUS, str);
                if (trainName.equals("Nachtbus"))
                    return newLine(id, operator, Product.BUS, str);
                if (trainName.equals("Anrufsammeltaxi"))
                    return newLine(id, operator, Product.BUS, str);
                if (trainName.equals("Ersatzverkehr"))
                    return newLine(id, operator, Product.BUS, str);
                if (trainName.equals("Vienna Airport Lines"))
                    return newLine(id, operator, Product.BUS, str);
            }
        } else if ("0".equals(mot)) {
            if (("EC".equals(trainType) || "EuroCity".equals(trainName) || "Eurocity".equals(trainName))
                    && trainNum != null)
                return newLine(id, operator, Product.HIGH_SPEED_TRAIN, "EC" + trainNumStr);
            if (("ECE".equals(trainType) || "Eurocity-Express".equals(trainName)) && trainNum != null)
                return newLine(id, operator, Product.HIGH_SPEED_TRAIN, "ECE" + trainNumStr);
            if (("EN".equals(trainType) || "EuroNight".equals(trainName)) && trainNum != null)
                return newLine(id, operator, Product.HIGH_SPEED_TRAIN, "EN" + trainNumStr);
            if (("IC".equals(trainType) || "IC".equals(trainName) || "InterCity".equals(trainName)) && trainNum != null)
                return newLine(id, operator, Product.HIGH_SPEED_TRAIN, "IC" + trainNumStr);
            if ("IC21".equals(trainNum) && trainName == null)
                return newLine(id, operator, Product.HIGH_SPEED_TRAIN, trainNum);
            if ("IC40".equals(trainNum) && trainName == null)
                return newLine(id, operator, Product.HIGH_SPEED_TRAIN, trainNum);
            if (("ICE".equals(trainType) || "ICE".equals(trainName) || "Intercity-Express".equals(trainName))
                    && trainNum != null)
                return newLine(id, operator, Product.HIGH_SPEED_TRAIN, "ICE" + trainNumStr);
            if (("ICN".equals(trainType) || "InterCityNight".equals(trainName)) && trainNum != null)
                return newLine(id, operator, Product.HIGH_SPEED_TRAIN, "ICN" + trainNumStr);
            if (("X".equals(trainType) || "InterConnex".equals(trainName)) && trainNum != null)
                return newLine(id, operator, Product.HIGH_SPEED_TRAIN, "X" + trainNumStr);
            if (("CNL".equals(trainType) || "CityNightLine".equals(trainName)) && trainNum != null)
                return newLine(id, operator, Product.HIGH_SPEED_TRAIN, "CNL" + trainNumStr);
            if (("THA".equals(trainType) || "Thalys".equals(trainName)) && trainNum != null)
                return newLine(id, operator, Product.HIGH_SPEED_TRAIN, "THA" + trainNumStr);
            if ("RHI".equals(trainType) && trainNum != null)
                return newLine(id, operator, Product.HIGH_SPEED_TRAIN, "RHI" + trainNumStr);
            if (("TGV".equals(trainType) || "TGV".equals(trainName)) && trainNum != null)
                return newLine(id, operator, Product.HIGH_SPEED_TRAIN, "TGV" + trainNumStr);
            if ("TGD".equals(trainType) && trainNum != null)
                return newLine(id, operator, Product.HIGH_SPEED_TRAIN, "TGD" + trainNumStr);
            if ("INZ".equals(trainType) && trainNum != null)
                return newLine(id, operator, Product.HIGH_SPEED_TRAIN, "INZ" + trainNumStr);
            if (("RJ".equals(trainType) || "railjet".equals(trainName)))
                return newLine(id, operator, Product.HIGH_SPEED_TRAIN, "RJ" + trainNumStr);
            if (("RJX".equals(trainType) || "railjet xpress".equals(trainName)))
                return newLine(id, operator, Product.HIGH_SPEED_TRAIN, "RJX" + trainNumStr);
            if (("WB".equals(trainType) || "WESTbahn".equals(trainName)) && trainNum != null)
                return newLine(id, operator, Product.HIGH_SPEED_TRAIN, "WB" + trainNumStr);
            if (("HKX".equals(trainType) || "Hamburg-Köln-Express".equals(trainName)) && trainNum != null)
                return newLine(id, operator, Product.HIGH_SPEED_TRAIN, "HKX" + trainNumStr);
            if ("INT".equals(trainType) && trainNum != null) // SVV, VAGFR
                return newLine(id, operator, Product.HIGH_SPEED_TRAIN, "INT" + trainNumStr);
            if (("SC".equals(trainType) || "SC Pendolino".equals(trainName)) && trainNum != null) // SuperCity
                return newLine(id, operator, Product.HIGH_SPEED_TRAIN, "SC" + trainNumStr);
            if ("DRF".equals(trainType) && trainNum != null) // DRF is Flix-Train, report as FLX
                return newLine(id, operator, Product.HIGH_SPEED_TRAIN, "FLX" + trainNumStr);
            if ("ECB".equals(trainType) && trainNum != null) // EC, Verona-München
                return newLine(id, operator, Product.HIGH_SPEED_TRAIN, "ECB" + trainNumStr);
            if ("ES".equals(trainType) && trainNum != null) // Eurostar Italia
                return newLine(id, operator, Product.HIGH_SPEED_TRAIN, "ES" + trainNumStr);
            if (("EST".equals(trainType) || "EUROSTAR".equals(trainName)) && trainNum != null)
                return newLine(id, operator, Product.HIGH_SPEED_TRAIN, "EST" + trainNumStr);
            if ("EIC".equals(trainType) && trainNum != null) // Ekspres InterCity, Polen
                return newLine(id, operator, Product.HIGH_SPEED_TRAIN, "EIC" + trainNumStr);
            if ("MT".equals(trainType) && "Schnee-Express".equals(trainName) && trainNum != null)
                return newLine(id, operator, Product.HIGH_SPEED_TRAIN, "MT" + trainNumStr);
            if (("TLK".equals(trainType) || "Tanie Linie Kolejowe".equals(trainName)) && trainNum != null)
                return newLine(id, operator, Product.HIGH_SPEED_TRAIN, "TLK" + trainNumStr);
            if ("DNZ".equals(trainType) && trainNum != null) // Nacht-Schnellzug
                return newLine(id, operator, Product.HIGH_SPEED_TRAIN, "DNZ" + trainNumStr);
            if ("AVE".equals(trainType) && trainNum != null) // klimatisierter Hochgeschwindigkeitszug
                return newLine(id, operator, Product.HIGH_SPEED_TRAIN, "DNZ" + trainNumStr);
            if ("ARC".equals(trainType) && trainNum != null) // Arco/Alvia/Avant (Renfe), Spanien
                return newLine(id, operator, Product.HIGH_SPEED_TRAIN, "ARC" + trainNumStr);
            if ("HOT".equals(trainType) && trainNum != null) // Spanien, Nacht
                return newLine(id, operator, Product.HIGH_SPEED_TRAIN, "HOT" + trainNumStr);
            if ("LCM".equals(trainType) && "Locomore".equals(trainName) && trainNum != null)
                return newLine(id, operator, Product.HIGH_SPEED_TRAIN, "LCM" + trainNumStr);
            if ("Locomore".equals(longName))
                return newLine(id, operator, Product.HIGH_SPEED_TRAIN, "LOC" + trainNumStr);
            if ("NJ".equals(trainType) && trainNum != null) // NightJet
                return newLine(id, operator, Product.HIGH_SPEED_TRAIN, "NJ" + trainNumStr);
            if ("FLX".equals(trainType) && "FlixTrain".equals(trainName) && trainNum != null)
                return newLine(id, operator, Product.HIGH_SPEED_TRAIN, "FLX" + trainNumStr);

            if ("IR".equals(trainType) || "Interregio".equals(trainName) || "InterRegio".equals(trainName))
                return newLine(id, operator, Product.REGIONAL_TRAIN, "IR" + trainNumStr);
            if ("IR13".equals(trainNum) && trainName == null)
                return newLine(id, operator, Product.REGIONAL_TRAIN, trainNum);
            if ("IR36".equals(trainNum) && trainName == null)
                return newLine(id, operator, Product.REGIONAL_TRAIN, trainNum);
            if ("IR37".equals(trainNum) && trainName == null)
                return newLine(id, operator, Product.REGIONAL_TRAIN, trainNum);
            if ("IR75".equals(trainNum) && trainName == null)
                return newLine(id, operator, Product.REGIONAL_TRAIN, trainNum);
            if ("IRE".equals(trainType) || "Interregio-Express".equals(trainName))
                return newLine(id, operator, Product.REGIONAL_TRAIN, "IRE" + trainNumStr);
            if (trainType == null && trainNum != null && P_LINE_IRE.matcher(trainNum).matches())
                return newLine(id, operator, Product.REGIONAL_TRAIN, trainNum);
            if ("RE".equals(trainType) || "Regional-Express".equals(trainName))
                return newLine(id, operator, Product.REGIONAL_TRAIN, "RE" + trainNumStr);
            if ("RE".equals(trainNum) && trainName == null)
                return newLine(id, operator, Product.REGIONAL_TRAIN, "RE");
            if (trainType == null && trainNum != null && P_LINE_RE.matcher(trainNum).matches())
                return newLine(id, operator, Product.REGIONAL_TRAIN, trainNumStr);
            if ("RE3 / RB30".equals(trainNum) && trainType == null && trainName == null)
                return newLine(id, operator, Product.REGIONAL_TRAIN, "RE3/RB30");
            if ("Regionalexpress".equals(trainName))
                return newLine(id, operator, Product.REGIONAL_TRAIN, symbol);
            if ("R-Bahn".equals(trainName))
                return newLine(id, operator, Product.REGIONAL_TRAIN, symbol);
            if ("RE1 (RRX)".equals(trainNum))
                return newLine(id, operator, Product.REGIONAL_TRAIN, "RE1");
            if ("RE5 (RRX)".equals(trainNum))
                return newLine(id, operator, Product.REGIONAL_TRAIN, "RE5");
            if ("RE6 (RRX)".equals(trainNum))
                return newLine(id, operator, Product.REGIONAL_TRAIN, "RE6");
            if ("RE11 (RRX)".equals(trainNum))
                return newLine(id, operator, Product.REGIONAL_TRAIN, "RE11");
            if ("RB-Bahn".equals(trainName))
                return newLine(id, operator, Product.REGIONAL_TRAIN, symbol);
            if (trainType == null && "RB67/71".equals(trainNum))
                return newLine(id, operator, Product.REGIONAL_TRAIN, trainNum);
            if (trainType == null && "RB65/68".equals(trainNum))
                return newLine(id, operator, Product.REGIONAL_TRAIN, trainNum);
            if ("RE-Bahn".equals(trainName))
                return newLine(id, operator, Product.REGIONAL_TRAIN, symbol);
            if ("REX".equals(trainType)) // RegionalExpress, Österreich
                return newLine(id, operator, Product.REGIONAL_TRAIN, "REX" + trainNumStr);
            if (("RB".equals(trainType) || "Regionalbahn".equals(trainName)) && trainNum != null)
                return newLine(id, operator, Product.REGIONAL_TRAIN, "RB" + trainNumStr);
            if ("RB".equals(trainNum) && trainName == null)
                return newLine(id, operator, Product.REGIONAL_TRAIN, "RB");
            if (trainType == null && trainNum != null && P_LINE_RB.matcher(trainNum).matches())
                return newLine(id, operator, Product.REGIONAL_TRAIN, trainNum);
            if ("Abellio-Zug".equals(trainName))
                return newLine(id, operator, Product.REGIONAL_TRAIN, symbol);
            if ("Westfalenbahn".equals(trainName))
                return newLine(id, operator, Product.REGIONAL_TRAIN, symbol);
            if ("Chiemseebahn".equals(trainName))
                return newLine(id, operator, Product.REGIONAL_TRAIN, symbol);
            if ("R".equals(trainType) || "Regionalzug".equals(trainName))
                return newLine(id, operator, Product.REGIONAL_TRAIN, "R" + trainNumStr);
            if (trainType == null && trainNum != null && P_LINE_R.matcher(trainNum).matches())
                return newLine(id, operator, Product.REGIONAL_TRAIN, trainNum);
            if ("D".equals(trainType) || "Schnellzug".equals(trainName))
                return newLine(id, operator, Product.REGIONAL_TRAIN, "D" + trainNumStr);
            if ("E".equals(trainType) || "Eilzug".equals(trainName))
                return newLine(id, operator, Product.REGIONAL_TRAIN, "E" + trainNumStr);
            if ("WFB".equals(trainType) || "WestfalenBahn".equals(trainName))
                return newLine(id, operator, Product.REGIONAL_TRAIN, "WFB" + trainNumStr);
            if (("NWB".equals(trainType) || "NordWestBahn".equals(trainName)) && trainNum != null)
                return newLine(id, operator, Product.REGIONAL_TRAIN, "NWB" + trainNumStr);
            if ("WES".equals(trainType) || "Westbahn".equals(trainName))
                return newLine(id, operator, Product.REGIONAL_TRAIN, "WES" + trainNumStr);
            if ("ERB".equals(trainType) || "eurobahn".equals(trainName))
                return newLine(id, operator, Product.REGIONAL_TRAIN, "ERB" + trainNumStr);
            if ("CAN".equals(trainType) || "cantus Verkehrsgesellschaft".equals(trainName))
                return newLine(id, operator, Product.REGIONAL_TRAIN, "CAN" + trainNumStr);
            if ("HEX".equals(trainType) || "Veolia Verkehr Sachsen-Anhalt".equals(trainName))
                return newLine(id, operator, Product.REGIONAL_TRAIN, "HEX" + trainNumStr);
            if ("EB".equals(trainType) || "Erfurter Bahn".equals(trainName))
                return newLine(id, operator, Product.REGIONAL_TRAIN, "EB" + trainNumStr);
            if ("Erfurter Bahn".equals(longName))
                return newLine(id, operator, Product.REGIONAL_TRAIN, "EB");
            if ("EBx".equals(trainType) || "Erfurter Bahn Express".equals(trainName))
                return newLine(id, operator, Product.REGIONAL_TRAIN, "EBx" + trainNumStr);
            if ("Erfurter Bahn Express".equals(longName) && symbol == null)
                return newLine(id, operator, Product.REGIONAL_TRAIN, "EBx");
            if ("MR".equals(trainType) && "Märkische Regiobahn".equals(trainName) && trainNum != null)
                return newLine(id, operator, Product.REGIONAL_TRAIN, "MR" + trainNumStr);
            if ("MRB".equals(trainType) || "Mitteldeutsche Regiobahn".equals(trainName))
                return newLine(id, operator, Product.REGIONAL_TRAIN, "MRB" + trainNumStr);
            if ("MRB26".equals(trainNum) && trainType == null)
                return newLine(id, operator, Product.REGIONAL_TRAIN, trainNum);
            if ("ABR".equals(trainType) || "ABELLIO Rail NRW GmbH".equals(trainName))
                return newLine(id, operator, Product.REGIONAL_TRAIN, "ABR" + trainNumStr);
            if ("NEB".equals(trainType) || "NEB Niederbarnimer Eisenbahn".equals(trainName))
                return newLine(id, operator, Product.REGIONAL_TRAIN, "NEB" + trainNumStr);
            if ("OE".equals(trainType) || "Ostdeutsche Eisenbahn GmbH".equals(trainName))
                return newLine(id, operator, Product.REGIONAL_TRAIN, "OE" + trainNumStr);
            if ("Ostdeutsche Eisenbahn GmbH".equals(longName) && symbol == null)
                return newLine(id, operator, Product.REGIONAL_TRAIN, "OE");
            if ("ODE".equals(trainType) && symbol != null)
                return newLine(id, operator, Product.REGIONAL_TRAIN, symbol);
            if ("OLA".equals(trainType) || "Ostseeland Verkehr GmbH".equals(trainName))
                return newLine(id, operator, Product.REGIONAL_TRAIN, "OLA" + trainNumStr);
            if ("UBB".equals(trainType) || "Usedomer Bäderbahn".equals(trainName))
                return newLine(id, operator, Product.REGIONAL_TRAIN, "UBB" + trainNumStr);
            if ("EVB".equals(trainType) || "ELBE-WESER GmbH".equals(trainName))
                return newLine(id, operator, Product.REGIONAL_TRAIN, "EVB" + trainNumStr);
            if ("RTB".equals(trainType) || "Rurtalbahn GmbH".equals(trainName))
                return newLine(id, operator, Product.REGIONAL_TRAIN, "RTB" + trainNumStr);
            if ("STB".equals(trainType) || "Süd-Thüringen-Bahn".equals(trainName))
                return newLine(id, operator, Product.REGIONAL_TRAIN, "STB" + trainNumStr);
            if ("HTB".equals(trainType) || "Hellertalbahn".equals(trainName))
                return newLine(id, operator, Product.REGIONAL_TRAIN, "HTB" + trainNumStr);
            if ("VBG".equals(trainType) || "Vogtlandbahn".equals(trainName))
                return newLine(id, operator, Product.REGIONAL_TRAIN, "VBG" + trainNumStr);
            if ("CB".equals(trainType) || "City-Bahn Chemnitz".equals(trainName))
                return newLine(id, operator, Product.REGIONAL_TRAIN, "CB" + trainNumStr);
            if (trainType == null && ("C11".equals(trainNum) || "C13".equals(trainNum) || "C14".equals(trainNum)
                    || "C15".equals(trainNum)))
                return newLine(id, operator, Product.REGIONAL_TRAIN, trainNum);
            if ("CB523".equals(trainNum))
                return newLine(id, operator, Product.REGIONAL_TRAIN, trainNum);
            if ("VEC".equals(trainType) || "vectus Verkehrsgesellschaft".equals(trainName))
                return newLine(id, operator, Product.REGIONAL_TRAIN, "VEC" + trainNumStr);
            if ("HzL".equals(trainType) || "Hohenzollerische Landesbahn AG".equals(trainName))
                return newLine(id, operator, Product.REGIONAL_TRAIN, "HzL" + trainNumStr);
            if ("SBB".equals(trainType) || "SBB GmbH".equals(trainName))
                return newLine(id, operator, Product.REGIONAL_TRAIN, "SBB" + trainNumStr);
            if ("MBB".equals(trainType) || "Mecklenburgische Bäderbahn Molli".equals(trainName))
                return newLine(id, operator, Product.REGIONAL_TRAIN, "MBB" + trainNumStr);
            if ("OS".equals(trainType)) // Osobní vlak
                return newLine(id, operator, Product.REGIONAL_TRAIN, "OS" + trainNumStr);
            if ("SP".equals(trainType) || "Sp".equals(trainType)) // Spěšný vlak
                return newLine(id, operator, Product.REGIONAL_TRAIN, "SP" + trainNumStr);
            if ("Dab".equals(trainType) || "Daadetalbahn".equals(trainName))
                return newLine(id, operator, Product.REGIONAL_TRAIN, "Dab" + trainNumStr);
            if ("FEG".equals(trainType) || "Freiberger Eisenbahngesellschaft".equals(trainName))
                return newLine(id, operator, Product.REGIONAL_TRAIN, "FEG" + trainNumStr);
            if ("ARR".equals(trainType) || "ARRIVA".equals(trainName))
                return newLine(id, operator, Product.REGIONAL_TRAIN, "ARR" + trainNumStr);
            if ("HSB".equals(trainType) || "Harzer Schmalspurbahn".equals(trainName))
                return newLine(id, operator, Product.REGIONAL_TRAIN, "HSB" + trainNumStr);
            if ("ALX".equals(trainType) || "alex - Länderbahn und Vogtlandbahn GmbH".equals(trainName))
                return newLine(id, operator, Product.REGIONAL_TRAIN, "ALX" + trainNumStr);
            if ("EX".equals(trainType) || "Fatra".equals(trainName))
                return newLine(id, operator, Product.REGIONAL_TRAIN, "EX" + trainNumStr);
            if ("ME".equals(trainType) || "metronom".equals(trainName))
                return newLine(id, operator, Product.REGIONAL_TRAIN, "ME" + trainNumStr);
            if ("metronom".equals(longName))
                return newLine(id, operator, Product.REGIONAL_TRAIN, "ME");
            if ("MEr".equals(trainType))
                return newLine(id, operator, Product.REGIONAL_TRAIN, "MEr" + trainNumStr);
            if ("AKN".equals(trainType) || "AKN Eisenbahn AG".equals(trainName))
                return newLine(id, operator, Product.REGIONAL_TRAIN, "AKN" + trainNumStr);
            if ("SOE".equals(trainType) || "Sächsisch-Oberlausitzer Eisenbahngesellschaft".equals(trainName))
                return newLine(id, operator, Product.REGIONAL_TRAIN, "SOE" + trainNumStr);
            if ("VIA".equals(trainType) || "VIAS GmbH".equals(trainName))
                return newLine(id, operator, Product.REGIONAL_TRAIN, "VIA" + trainNumStr);
            if ("BRB".equals(trainType) || "Bayerische Regiobahn".equals(trainName))
                return newLine(id, operator, Product.REGIONAL_TRAIN, "BRB" + trainNumStr);
            if ("BLB".equals(trainType) || "Berchtesgadener Land Bahn".equals(trainName))
                return newLine(id, operator, Product.REGIONAL_TRAIN, "BLB" + trainNumStr);
            if ("HLB".equals(trainType) || "Hessische Landesbahn".equals(trainName))
                return newLine(id, operator, Product.REGIONAL_TRAIN, "HLB" + trainNumStr);
            if ("NOB".equals(trainType) || "NordOstseeBahn".equals(trainName))
                return newLine(id, operator, Product.REGIONAL_TRAIN, "NOB" + trainNumStr);
            if ("NBE".equals(trainType) || "Nordbahn Eisenbahngesellschaft".equals(trainName))
                return newLine(id, operator, Product.REGIONAL_TRAIN, "NBE" + trainNumStr);
            if ("VEN".equals(trainType) || "Rhenus Veniro".equals(trainName))
                return newLine(id, operator, Product.REGIONAL_TRAIN, "VEN" + trainType);
            if ("DPN".equals(trainType) || "Nahreisezug".equals(trainName))
                return newLine(id, operator, Product.REGIONAL_TRAIN, "DPN" + trainNumStr);
            if ("RBG".equals(trainType) || "Regental Bahnbetriebs GmbH".equals(trainName))
                return newLine(id, operator, Product.REGIONAL_TRAIN, "RBG" + trainNumStr);
            if ("BOB".equals(trainType) || "Bodensee-Oberschwaben-Bahn".equals(trainName))
                return newLine(id, operator, Product.REGIONAL_TRAIN, "BOB" + trainNumStr);
            if ("VE".equals(trainType) || "Vetter".equals(trainName))
                return newLine(id, operator, Product.REGIONAL_TRAIN, "VE" + trainNumStr);
            if ("SDG".equals(trainType) || "SDG Sächsische Dampfeisenbahngesellschaft mbH".equals(trainName))
                return newLine(id, operator, Product.REGIONAL_TRAIN, "SDG" + trainNumStr);
            if ("PRE".equals(trainType) || "Pressnitztalbahn".equals(trainName))
                return newLine(id, operator, Product.REGIONAL_TRAIN, "PRE" + trainNumStr);
            if ("VEB".equals(trainType) || "Vulkan-Eifel-Bahn".equals(trainName))
                return newLine(id, operator, Product.REGIONAL_TRAIN, "VEB" + trainNumStr);
            if ("neg".equals(trainType) || "Norddeutsche Eisenbahn Gesellschaft".equals(trainName))
                return newLine(id, operator, Product.REGIONAL_TRAIN, "neg" + trainNumStr);
            if ("AVG".equals(trainType) || "Felsenland-Express".equals(trainName))
                return newLine(id, operator, Product.REGIONAL_TRAIN, "AVG" + trainNumStr);
            if ("P".equals(trainType) || "BayernBahn Betriebs-GmbH".equals(trainName)
                    || "Brohltalbahn".equals(trainName) || "Kasbachtalbahn".equals(trainName))
                return newLine(id, operator, Product.REGIONAL_TRAIN, "P" + trainNumStr);
            if ("SBS".equals(trainType) || "Städtebahn Sachsen".equals(trainName))
                return newLine(id, operator, Product.REGIONAL_TRAIN, "SBS" + trainNumStr);
            if ("SES".equals(trainType) || "Städteexpress Sachsen".equals(trainName))
                return newLine(id, operator, Product.REGIONAL_TRAIN, "SES" + trainNumStr);
            if ("SB-".equals(trainType)) // Städtebahn Sachsen
                return newLine(id, operator, Product.REGIONAL_TRAIN, "SB" + trainNumStr);
            if ("ag".equals(trainType)) // agilis
                return newLine(id, operator, Product.REGIONAL_TRAIN, "ag" + trainNumStr);
            if ("agi".equals(trainType) || "agilis".equals(trainName))
                return newLine(id, operator, Product.REGIONAL_TRAIN, "agi" + trainNumStr);
            if ("as".equals(trainType) || "agilis-Schnellzug".equals(trainName))
                return newLine(id, operator, Product.REGIONAL_TRAIN, "as" + trainNumStr);
            if ("TLX".equals(trainType) || "TRILEX".equals(trainName)) // Trilex (Vogtlandbahn)
                return newLine(id, operator, Product.REGIONAL_TRAIN, "TLX" + trainNumStr);
            if ("MSB".equals(trainType) || "Mainschleifenbahn".equals(trainName))
                return newLine(id, operator, Product.REGIONAL_TRAIN, "MSB" + trainNumStr);
            if ("BE".equals(trainType) || "Bentheimer Eisenbahn".equals(trainName))
                return newLine(id, operator, Product.REGIONAL_TRAIN, "BE" + trainNumStr);
            if ("erx".equals(trainType) || "erixx - Der Heidesprinter".equals(trainName))
                return newLine(id, operator, Product.REGIONAL_TRAIN, "erx" + trainNumStr);
            if (("ERX".equals(trainType) || "Erixx".equals(trainName)) && trainNum != null)
                return newLine(id, operator, Product.REGIONAL_TRAIN, "ERX" + trainNumStr);
            if ("SWE".equals(trainType) || "Südwestdeutsche Verkehrs-AG".equals(trainName) || "Südwestdeutsche Landesverkehrs-AG".equals(trainName))
                return newLine(id, operator, Product.REGIONAL_TRAIN, "SWE" + trainNumStr);
            if ("SWEG-Zug".equals(trainName)) // Südwestdeutschen Verkehrs-Aktiengesellschaft
                return newLine(id, operator, Product.REGIONAL_TRAIN, "SWEG" + trainNumStr);
            if (longName != null && longName.startsWith("SWEG-Zug"))
                return newLine(id, operator, Product.REGIONAL_TRAIN, "SWEG" + trainNumStr);
            if ("EGP Eisenbahngesellschaft Potsdam".equals(trainName))
                return newLine(id, operator, Product.REGIONAL_TRAIN, "EGP" + trainNumStr);
            if ("ÖBB".equals(trainType) || "ÖBB".equals(trainName))
                return newLine(id, operator, Product.REGIONAL_TRAIN, "ÖBB" + trainNumStr);
            if ("CAT".equals(trainType)) // City Airport Train Wien
                return newLine(id, operator, Product.REGIONAL_TRAIN, "CAT" + trainNumStr);
            if ("DZ".equals(trainType) || "Dampfzug".equals(trainName))
                return newLine(id, operator, Product.REGIONAL_TRAIN, "DZ" + trainNumStr);
            if ("CD".equals(trainType)) // Tschechien
                return newLine(id, operator, Product.REGIONAL_TRAIN, "CD" + trainNumStr);
            if ("VR".equals(trainType)) // Polen
                return newLine(id, operator, Product.REGIONAL_TRAIN, symbol);
            if ("PR".equals(trainType)) // Polen
                return newLine(id, operator, Product.REGIONAL_TRAIN, symbol);
            if ("KD".equals(trainType)) // Koleje Dolnośląskie (Niederschlesische Eisenbahn)
                return newLine(id, operator, Product.REGIONAL_TRAIN, symbol);
            if ("Koleje Dolnoslaskie".equals(trainName) && symbol != null) // Koleje Dolnośląskie
                return newLine(id, operator, Product.REGIONAL_TRAIN, symbol);
            if ("OO".equals(trainType) || "Ordinary passenger (o.pas.)".equals(trainName)) // GB
                return newLine(id, operator, Product.REGIONAL_TRAIN, "OO" + trainNumStr);
            if ("XX".equals(trainType) || "Express passenger    (ex.pas.)".equals(trainName)) // GB
                return newLine(id, operator, Product.REGIONAL_TRAIN, "XX" + trainNumStr);
            if ("XZ".equals(trainType) || "Express passenger sleeper".equals(trainName)) // GB
                return newLine(id, operator, Product.REGIONAL_TRAIN, "XZ" + trainNumStr);
            if ("ATB".equals(trainType)) // Autoschleuse Tauernbahn
                return newLine(id, operator, Product.REGIONAL_TRAIN, "ATB" + trainNumStr);
            if ("ATZ".equals(trainType)) // Autozug
                return newLine(id, operator, Product.REGIONAL_TRAIN, "ATZ" + trainNumStr);
            if ("AZ".equals(trainType) || "Auto-Zug".equals(trainName))
                return newLine(id, operator, Product.REGIONAL_TRAIN, "AZ" + trainNumStr);
            if ("AZS".equals(trainType) && trainNum != null)
                return newLine(id, operator, Product.REGIONAL_TRAIN, "AZS" + trainNumStr);
            if ("DWE".equals(trainType) || "Dessau-Wörlitzer Eisenbahn".equals(trainName))
                return newLine(id, operator, Product.REGIONAL_TRAIN, "DWE" + trainNumStr);
            if ("KTB".equals(trainType) || "Kandertalbahn".equals(trainName))
                return newLine(id, operator, Product.REGIONAL_TRAIN, "KTB" + trainNumStr);
            if ("CBC".equals(trainType) || "CBC".equals(trainName)) // City-Bahn Chemnitz
                return newLine(id, operator, Product.REGIONAL_TRAIN, "CBC" + trainNumStr);
            if ("Bernina Express".equals(trainName))
                return newLine(id, operator, Product.REGIONAL_TRAIN, trainNumStr);
            if ("STR".equals(trainType)) // Harzquerbahn, Nordhausen
                return newLine(id, operator, Product.REGIONAL_TRAIN, "STR" + trainNumStr);
            if ("EXT".equals(trainType) || "Extrazug".equals(trainName))
                return newLine(id, operator, Product.REGIONAL_TRAIN, "EXT" + trainNumStr);
            if ("Heritage Railway".equals(trainName)) // GB
                return newLine(id, operator, Product.REGIONAL_TRAIN, symbol);
            if ("WTB".equals(trainType) || "Wutachtalbahn".equals(trainName))
                return newLine(id, operator, Product.REGIONAL_TRAIN, "WTB" + trainNumStr);
            if ("DB".equals(trainType) || "DB Regio".equals(trainName))
                return newLine(id, operator, Product.REGIONAL_TRAIN, "DB" + trainNumStr);
            if ("M".equals(trainType) && "Meridian".equals(trainName))
                return newLine(id, operator, Product.REGIONAL_TRAIN, "M" + trainNumStr);
            if ("M".equals(trainType) && "Messezug".equals(trainName))
                return newLine(id, operator, Product.REGIONAL_TRAIN, "M" + trainNumStr);
            if ("EZ".equals(trainType)) // ÖBB Erlebniszug
                return newLine(id, operator, Product.REGIONAL_TRAIN, "EZ" + trainNumStr);
            if ("DPF".equals(trainType))
                return newLine(id, operator, Product.REGIONAL_TRAIN, "DPF" + trainNumStr);
            if ("WBA".equals(trainType) || "Waldbahn".equals(trainName))
                return newLine(id, operator, Product.REGIONAL_TRAIN, "WBA" + trainNumStr);
            if ("ÖB".equals(trainType) && "Öchsle-Bahn-Betriebsgesellschaft mbH".equals(trainName) && trainNum != null)
                return newLine(id, operator, Product.REGIONAL_TRAIN, "ÖB" + trainNumStr);
            if ("ÖBA".equals(trainType) && trainNum != null) // Eisenbahn-Betriebsgesellschaft Ochsenhausen
                return newLine(id, operator, Product.REGIONAL_TRAIN, "ÖBA" + trainNumStr);
            if (("UEF".equals(trainType) || "Ulmer Eisenbahnfreunde".equals(trainName)) && trainNum != null)
                return newLine(id, operator, Product.REGIONAL_TRAIN, "UEF" + trainNumStr);
            if (("DBG".equals(trainType) || "Döllnitzbahn".equals(trainName)) && trainNum != null)
                return newLine(id, operator, Product.REGIONAL_TRAIN, "DBG" + trainNumStr);
            if (("TL".equals(trainType) || "TL".equals(trainName) || "Trilex".equals(trainName)) && trainNum != null)
                return newLine(id, operator, Product.REGIONAL_TRAIN, "TL" + trainNumStr);
            if (("OPB".equals(trainType) || "oberpfalzbahn".equals(trainName)) && trainNum != null)
                return newLine(id, operator, Product.REGIONAL_TRAIN, "OPB" + trainNumStr);
            if (("OPX".equals(trainType) || "oberpfalz-express".equals(trainName)) && trainNum != null)
                return newLine(id, operator, Product.REGIONAL_TRAIN, "OPX" + trainNumStr);
            if (("LEO".equals(trainType) || "Chiemgauer Lokalbahn".equals(trainName)) && trainNum != null)
                return newLine(id, operator, Product.REGIONAL_TRAIN, "LEO" + trainNumStr);
            if (("VAE".equals(trainType) || "Voralpen-Express".equals(trainName)) && trainNum != null)
                return newLine(id, operator, Product.REGIONAL_TRAIN, "VAE" + trainNumStr);
            if (("V6".equals(trainType) || "vlexx".equals(trainName)) && trainNum != null)
                return newLine(id, operator, Product.REGIONAL_TRAIN, "vlexx" + trainNumStr);
            if (("ARZ".equals(trainType) || "Autoreisezug".equals(trainName)) && trainNum != null)
                return newLine(id, operator, Product.REGIONAL_TRAIN, "ARZ" + trainNumStr);
            if ("RR".equals(trainType))
                return newLine(id, operator, Product.REGIONAL_TRAIN, "RR" + trainNumStr);
            if (("TER".equals(trainType) || "Train Express Regional".equals(trainName)) && trainNum != null)
                return newLine(id, operator, Product.REGIONAL_TRAIN, "TER" + trainNumStr);
            if (("ENO".equals(trainType) || "enno".equals(trainName)) && trainNum != null)
                return newLine(id, operator, Product.REGIONAL_TRAIN, "ENO" + trainNumStr);
            if ("enno".equals(longName) && symbol == null)
                return newLine(id, operator, Product.REGIONAL_TRAIN, "enno");
            if (("PLB".equals(trainType) || "Pinzgauer Lokalbahn".equals(trainName)) && trainNum != null)
                return newLine(id, operator, Product.REGIONAL_TRAIN, "PLB" + trainNumStr);
            if (("NX".equals(trainType) || "National Express".equals(trainName)) && trainNum != null)
                return newLine(id, operator, Product.REGIONAL_TRAIN, "NX" + trainNumStr);
            if (("SE".equals(trainType) || "ABELLIO Rail Mitteldeutschland GmbH".equals(trainName)) && trainNum != null)
                return newLine(id, operator, Product.REGIONAL_TRAIN, "SE" + trainNumStr);
            if (("DNA".equals(trainType) && trainNum != null)) // Dieselnetz Augsburg
                return newLine(id, operator, Product.REGIONAL_TRAIN, "DNA" + trainNumStr);
            if ("Dieselnetz".equals(trainType) && "Augsburg".equals(trainNum))
                return newLine(id, operator, Product.REGIONAL_TRAIN, "DNA");
            if (("SAB".equals(trainType) || "Schwäbische Alb-Bahn".equals(trainName)) && trainNum != null)
                return newLine(id, operator, Product.REGIONAL_TRAIN, "SAB" + trainNumStr);
            if (symbol != null && P_LINE_MEX.matcher(symbol).matches()) // Metropolexpress
                return newLine(id, operator, Product.REGIONAL_TRAIN, symbol);
            if (trainType == null && trainNum != null && P_LINE_MEX.matcher(trainNum).matches()) // Metropolexpress
                return newLine(id, operator, Product.REGIONAL_TRAIN, trainNum);
            if ("FEX".equals(trainNum))
                return newLine(id, operator, Product.REGIONAL_TRAIN, "FEX");
            if (("FEX".equals(trainType) || "Flughafen-Express".equals(trainName)) && trainNum != null)
                return newLine(id, operator, Product.REGIONAL_TRAIN, "FEX" + trainNumStr);

            if (("BSB".equals(trainType) || "Breisgau-S-Bahn Gmbh".equals(trainName)) && trainNum != null)
                return newLine(id, operator, Product.REGIONAL_TRAIN, "BSB" + trainNumStr);
            if ("BSB-Zug".equals(trainName) && trainNum != null) // Breisgau-S-Bahn
                return newLine(id, operator, Product.SUBURBAN_TRAIN, trainNum);
            if ("BSB-Zug".equals(trainName) && trainNum == null)
                return newLine(id, operator, Product.SUBURBAN_TRAIN, "BSB");
            if (longName != null && longName.startsWith("BSB-Zug"))
                return newLine(id, operator, Product.SUBURBAN_TRAIN, "BSB" + trainNumStr);
            if ("RSB".equals(trainType)) // Regionalschnellbahn, Wien
                return newLine(id, operator, Product.SUBURBAN_TRAIN, "RSB" + trainNumStr);
            if ("RS18".equals(trainNum) && trainType == null) // Nahverkehrszug Maastricht - Valkenburg - Heerlen
                return newLine(id, operator, Product.SUBURBAN_TRAIN, "RS18");
            if ("RER".equals(trainName) && symbol != null && symbol.length() == 1) // Réseau Express Régional
                return newLine(id, operator, Product.SUBURBAN_TRAIN, symbol);
            if ("S".equals(trainType))
                return newLine(id, operator, Product.SUBURBAN_TRAIN, "S" + trainNumStr);
            if ("S-Bahn".equals(trainName))
                return newLine(id, operator, Product.SUBURBAN_TRAIN, "S" + trainNumStr);
            if ("RS".equals(trainType) && trainNum != null) // Regio S-Bahn
                return newLine(id, operator, Product.SUBURBAN_TRAIN, "RS" + trainNumStr);

            if ("RT".equals(trainType) || "RegioTram".equals(trainName))
                return newLine(id, operator, Product.TRAM, "RT" + trainNumStr);
            if ("RT4".equals(symbol) && trainType == null)
                return newLine(id, operator, Product.TRAM, "RT4");
            if ("RT5".equals(symbol) && trainType == null)
                return newLine(id, operator, Product.TRAM, "RT5");

            if ("Bus".equals(trainType) && trainNum != null)
                return newLine(id, operator, Product.BUS, trainNum);
            if ("Bus".equals(longName) && symbol == null)
                return newLine(id, operator, Product.BUS, longName);
            if ("SEV".equals(trainType) || "SEV".equals(trainNum) || "SEV".equals(trainName) || "SEV".equals(symbol)
                    || "BSV".equals(trainType) || "Ersatzverkehr".equals(trainName)
                    || "Schienenersatzverkehr".equals(trainName))
                return newLine(id, operator, Product.BUS, "SEV" + trainNumStr);
            if ("Bus replacement".equals(trainName)) // GB
                return newLine(id, operator, Product.BUS, "BR");
            if ("BR".equals(trainType) && trainName != null && trainName.startsWith("Bus")) // GB
                return newLine(id, operator, Product.BUS, "BR" + trainNumStr);
            if ("EXB".equals(trainType) && trainNum != null)
                return newLine(id, operator, Product.BUS, "EXB" + trainNumStr);

            if ("GB".equals(trainType)) // Gondelbahn
                return newLine(id, operator, Product.CABLECAR, "GB" + trainNumStr);
            if ("SB".equals(trainType)) // Seilbahn
                return newLine(id, operator, Product.SUBURBAN_TRAIN, "SB" + trainNumStr);

            if ("Zug".equals(trainName) && symbol != null)
                return newLine(id, operator, null, symbol);
            if ("Zug".equals(longName) && symbol == null)
                return newLine(id, operator, null, "Zug");
            if ("Zuglinie".equals(trainName) && symbol != null)
                return newLine(id, operator, null, symbol);
            if ("ZUG".equals(trainType) && trainNum != null)
                return newLine(id, operator, null, trainNum);
            if (symbol != null && P_LINE_NUMBER.matcher(symbol).matches() && trainType == null && trainName == null)
                return newLine(id, operator, null, symbol);
            if ("N".equals(trainType) && trainName == null && symbol == null)
                return newLine(id, operator, null, "N" + trainNumStr);
            if ("Train".equals(trainName))
                return newLine(id, operator, null, null);
            if ("PPN".equals(trainType) && "Osobowy".equals(trainName) && trainNum != null)
                return newLine(id, operator, null, "PPN" + trainNumStr);

            // generic
            if (trainName != null && trainType == null && trainNum == null)
                return newLine(id, operator, null, trainName);
            if (trainName == null && trainType == null && trainNum != null)
                return newLine(id, operator, null, trainNum);
            if (trainName == null && trainType == null && trainNum == null)
                return newLine(id, operator, null, "???");
        } else if ("1".equals(mot)) {
            if (symbol != null)
                return newLine(id, operator, Product.SUBURBAN_TRAIN, symbol);
            if (name != null && P_LINE_S.matcher(name).matches())
                return newLine(id, operator, Product.SUBURBAN_TRAIN, name);
            if ("S-Bahn".equals(trainName))
                return newLine(id, operator, Product.SUBURBAN_TRAIN, "S" + trainNumStr);
            if (symbol != null && symbol.equals(name)) {
                final Matcher m = P_LINE_S_DB.matcher(symbol);
                if (m.matches())
                    return newLine(id, operator, Product.SUBURBAN_TRAIN, m.group(1));
            }
            if ("REX".equals(trainType))
                return newLine(id, operator, Product.REGIONAL_TRAIN, "REX" + trainNumStr);
            return newLine(id, operator, Product.SUBURBAN_TRAIN, ParserUtils.firstNotEmpty(symbol, name));
        } else if ("2".equals(mot)) {
            return newLine(id, operator, Product.SUBWAY, name);
        } else if ("3".equals(mot) || "4".equals(mot)) {
            return newLine(id, operator, Product.TRAM, name);
        } else if ("5".equals(mot) || "6".equals(mot) || "7".equals(mot)) {
            if ("Schienenersatzverkehr".equals(name))
                return newLine(id, operator, Product.BUS, "SEV");
            return newLine(id, operator, Product.BUS, name);
        } else if ("8".equals(mot)) {
            return newLine(id, operator, Product.CABLECAR, name);
        } else if ("9".equals(mot)) {
            return newLine(id, operator, Product.FERRY, name);
        } else if ("10".equals(mot)) {
            return newLine(id, operator, Product.ON_DEMAND, name);
        } else if ("11".equals(mot)) {
            return newLine(id, operator, null, ParserUtils.firstNotEmpty(symbol, name));
        } else if ("12".equals(mot)) {
            if ("Schulbus".equals(trainName) && symbol != null)
                return newLine(id, operator, Product.BUS, symbol);
        } else if ("13".equals(mot)) {
            if (("SEV".equals(trainName) || "Ersatzverkehr".equals(trainName)) && trainType == null)
                return newLine(id, operator, Product.BUS, "SEV");
            if (trainNum != null)
                return newLine(id, operator, Product.REGIONAL_TRAIN, Objects.toString(trainType, "") + trainNumStr);
            return newLine(id, operator, Product.REGIONAL_TRAIN, name);
        } else if ("14".equals(mot) || "15".equals(mot) || "16".equals(mot)) {
            if (trainType != null || trainNum != null)
                return newLine(id, operator, Product.HIGH_SPEED_TRAIN, Objects.toString(trainType, "") + trainNumStr);
            return newLine(id, operator, Product.HIGH_SPEED_TRAIN, name);
        } else if ("17".equals(mot)) { // Schienenersatzverkehr
            if (trainNum == null && trainName != null && trainName.startsWith("Schienenersatz"))
                return newLine(id, operator, Product.BUS, "SEV");
            return newLine(id, operator, Product.BUS, name);
        } else if ("18".equals(mot)) { // Zug-Shuttle
            return newLine(id, operator, Product.REGIONAL_TRAIN, name);
        } else if ("19".equals(mot)) { // Bürgerbus
            if (("Bürgerbus".equals(trainName) || "BürgerBus".equals(trainName) || "Kleinbus".equals(trainName)) && symbol != null)
                return newLine(id, operator, Product.BUS, symbol);
            return newLine(id, operator, Product.BUS, name);
        }

        throw new InvalidDataException(
                "cannot normalize mot='" + mot + "' symbol='" + symbol + "' name='" + name + "' long='" + longName
                        + "' trainType='" + trainType + "' trainNum='" + trainNum + "' trainName='" + trainName + "'");
    }

    protected Line newLine(final String id, final String operator, final Product product, final String name) {
        return new Line(network, id, operator, product, name, null, null, null, null);
    }

    protected Line newLine(final String id, final String operator, final Product product, final String name, final Style style) {
        return new Line(network, id, operator, product, name, null, style, null, null);
    }

    protected Line newLine(final String id, final String operator, final Product product, final String label, final Style style, final String message) {
        return new Line(network, id, operator, product, label, null, style, null, message);
    }

    @Override
    public QueryDeparturesResult queryStationBoard(
            final Location station,
            final @Nullable Date time,
            final boolean arrivals,
            final int maxEvents,
            final EquivalentStationsMode equivsMode,
            final Set<Product> products,
            final boolean includeLinesAtStation) throws IOException {
        assertStationBoardMode(arrivals);
        requireNonNull(station.id);

        return xsltDepartureMonitorRequest(station.id, time, maxEvents, equivsMode != EquivalentStationsMode.KEEP_DISTINCT, products);
    }

    protected QueryDeparturesResult queryStationBoardMobile(
            final Location station,
            final @Nullable Date time,
            final boolean arrivals,
            final int maxEvents,
            final EquivalentStationsMode equivsMode,
            final Set<Product> products,
            final boolean includeLinesAtStation) throws IOException {
        assertStationBoardMode(arrivals);
        requireNonNull(station.id);

        return queryDeparturesMobile(station.id, time, maxEvents, equivsMode, products);
    }

    protected void appendDepartureMonitorRequestParameters(
            final HttpUrl.Builder url, final String stationId,
            final @Nullable Date time, final int maxDepartures,
            final boolean equivs, final Set<Product> products) {
        appendCommonRequestParams(url, "XML", true);
        url.addEncodedQueryParameter("type_dm", "stop");
        url.addEncodedQueryParameter("name_dm",
                ParserUtils.urlEncode(normalizeStationId(stationId), requestUrlEncoding));
        if (time != null)
            appendItdDateTimeParameters(url, time);
        url.addEncodedQueryParameter("useRealtime", "1");
        url.addEncodedQueryParameter("mode", "direct");
        url.addEncodedQueryParameter("ptOptionsActive", "1");
        url.addEncodedQueryParameter("deleteAssignedStops_dm", equivs ? "0" : "1");
        if (useProxFootSearch)
            url.addEncodedQueryParameter("useProxFootSearch", equivs ? "1" : "0");
        url.addEncodedQueryParameter("mergeDep", "1"); // merge departures
        if (maxDepartures > 0)
            url.addEncodedQueryParameter("limit", Integer.toString(maxDepartures));
        appendProductParameters(url, products);
    }

    private void appendItdDateTimeParameters(final HttpUrl.Builder url, final Date time) {
        appendDateTimeParameters(url, time, "itdDate", "itdTime");
    }

    private void appendDateTimeParameters(
            final HttpUrl.Builder url, final Date time,
            final String dateParamName, final String timeParamName) {
        final Calendar c = new GregorianCalendar(timeZone);
        c.setTime(time);
        final int year = c.get(Calendar.YEAR);
        final int month = c.get(Calendar.MONTH) + 1;
        final int day = c.get(Calendar.DAY_OF_MONTH);
        final int hour = c.get(Calendar.HOUR_OF_DAY);
        final int minute = c.get(Calendar.MINUTE);
        url.addEncodedQueryParameter(dateParamName, String.format(Locale.ENGLISH, "%04d%02d%02d", year, month, day));
        url.addEncodedQueryParameter(timeParamName, String.format(Locale.ENGLISH, "%02d%02d", hour, minute));
    }

    private QueryDeparturesResult xsltDepartureMonitorRequest(
            final String stationId, final @Nullable Date time,
            final int maxDepartures, final boolean equivs,
            final Set<Product> products) throws IOException {
        final HttpUrl.Builder url = departureMonitorEndpoint.newBuilder();
        appendDepartureMonitorRequestParameters(url, stationId, time, maxDepartures, equivs, products);
        final AtomicReference<QueryDeparturesResult> result = new AtomicReference<>();

        final HttpClient.Callback callback = (bodyPeek, body) -> {
            try {
// java.io.BufferedReader bufferedReader = new java.io.BufferedReader(body.charStream());
// bufferedReader.mark(10000000);
// String s;
// StringBuilder b = new StringBuilder();
// while ((s = bufferedReader.readLine()) != null) b.append(s);
// s = b.toString();
// bufferedReader.reset();
                final XmlPullParser pp = parserFactory.newPullParser();
// pp.setInput(bufferedReader);
                pp.setInput(body.charStream());
                final ResultHeader header = enterItdRequest(pp, null);

                final Date now = new Date();
                final QueryDeparturesResult r = new QueryDeparturesResult(header);

                XmlPullUtil.enter(pp, "itdDepartureMonitorRequest");
                XmlPullUtil.optSkipMultiple(pp, "itdMessage");

                final String nameState = processItdOdv(pp, "dm", (nameState1, location, matchQuality) -> {
                    if (location.type == LocationType.STATION)
                        if (findStationDepartures(r.stationDepartures, location.id) == null)
                            r.stationDepartures.add(new StationDepartures(location, new LinkedList<>(), new LinkedList<>()));
                });

                if (!"identified".equals(nameState)) {
                    result.set(new QueryDeparturesResult(header, QueryDeparturesResult.Status.INVALID_STATION));
                    return;
                }

                XmlPullUtil.optSkip(pp, "itdDateTime");

                XmlPullUtil.optSkip(pp, "itdDMDateTime");

                XmlPullUtil.optSkip(pp, "itdDateRange");

                XmlPullUtil.optSkip(pp, "itdTripOptions");

                XmlPullUtil.optSkip(pp, "itdMessage");

                if (XmlPullUtil.test(pp, "itdServingLines")) {
                    if (!pp.isEmptyElementTag()) {
                        XmlPullUtil.enter(pp, "itdServingLines");
                        while (XmlPullUtil.test(pp, "itdServingLine")) {
                            final String assignedStopId = XmlPullUtil.optAttr(pp, "assignedStopID", null);
                            final LineDestinationAndCancelled lineDestinationAndCancelled = processItdServingLine(
                                    pp);
                            final LineDestination lineDestination = new LineDestination(
                                    lineDestinationAndCancelled.line, lineDestinationAndCancelled.destination);

                            StationDepartures assignedStationDepartures;
                            if (assignedStopId == null)
                                assignedStationDepartures = r.stationDepartures.get(0);
                            else
                                assignedStationDepartures = findStationDepartures(r.stationDepartures,
                                        assignedStopId);

                            if (assignedStationDepartures == null)
                                assignedStationDepartures = new StationDepartures(
                                        new Location(LocationType.STATION, assignedStopId),
                                        new LinkedList<>(), new LinkedList<>());

                            final List<LineDestination> assignedStationDeparturesLines = requireNonNull(
                                    assignedStationDepartures.lines);
                            if (!assignedStationDeparturesLines.contains(lineDestination))
                                assignedStationDeparturesLines.add(lineDestination);
                        }
                        XmlPullUtil.skipExit(pp, "itdServingLines");
                    } else {
                        XmlPullUtil.next(pp);
                    }
                } else {
                    result.set(new QueryDeparturesResult(header, QueryDeparturesResult.Status.INVALID_STATION));
                    return;
                }

                XmlPullUtil.require(pp, "itdDepartureList");
                if (XmlPullUtil.optEnter(pp, "itdDepartureList")) {
                    final Calendar plannedDepartureTime = new GregorianCalendar(timeZone);
                    final Calendar predictedDepartureTime = new GregorianCalendar(timeZone);

                    while (XmlPullUtil.test(pp, "itdDeparture")) {
                        final String assignedStopId = XmlPullUtil.attr(pp, "stopID");

                        StationDepartures assignedStationDepartures = findStationDepartures(r.stationDepartures,
                                assignedStopId);
                        if (assignedStationDepartures == null) {
                            final Point coord = processCoordAttr(pp);

                            // final String name = normalizeLocationName(XmlPullUtil.attr(pp, "nameWO"));

                            assignedStationDepartures = new StationDepartures(
                                    new Location(LocationType.STATION, assignedStopId, coord),
                                    new LinkedList<>(), new LinkedList<>());
                        }

                        final Position position = parsePosition(XmlPullUtil.optAttr(pp, "platformName", null));

                        XmlPullUtil.enter(pp, "itdDeparture");

                        XmlPullUtil.require(pp, "itdDateTime");
                        plannedDepartureTime.clear();
                        processItdDateTime(pp, plannedDepartureTime);

                        XmlPullUtil.optSkip(pp, "itdDateTimeBaseTimetable");

                        predictedDepartureTime.clear();
                        if (XmlPullUtil.test(pp, "itdRTDateTime"))
                            processItdDateTime(pp, predictedDepartureTime);

                        XmlPullUtil.optSkip(pp, "itdFrequencyInfo");

                        XmlPullUtil.require(pp, "itdServingLine");
                        final boolean isRealtime = XmlPullUtil.attr(pp, "realtime").equals("1");
                        final LineDestinationAndCancelled lineDestinationAndCancelled = processItdServingLine(pp);

                        if (isRealtime && !predictedDepartureTime.isSet(Calendar.HOUR_OF_DAY))
                            predictedDepartureTime.setTimeInMillis(plannedDepartureTime.getTimeInMillis());

                        XmlPullUtil.skipExit(pp, "itdDeparture");

//                        if (!lineDestinationAndCancelled.cancelled) {
                            final Departure departure = createDeparture(
                                    now,
                                    false,
                                    PTDate.fromCalendar(plannedDepartureTime),
                                    predictedDepartureTime.isSet(Calendar.HOUR_OF_DAY)
                                            ? PTDate.fromCalendar(predictedDepartureTime) : null,
                                    position, null,
                                    lineDestinationAndCancelled.line,
                                    lineDestinationAndCancelled.destination,
                                    lineDestinationAndCancelled.cancelled,
                                    null,
                                    null,
                                    new EfaJourneyRef(
                                            lineDestinationAndCancelled.transportationId, stationId,
                                            lineDestinationAndCancelled.tripCode, plannedDepartureTime.getTime()));
                            assignedStationDepartures.departures.add(departure);
//                        }
                    }

                    XmlPullUtil.skipExit(pp, "itdDepartureList");
                }

                result.set(r);
            } catch (final XmlPullParserException | ParserException x) {
                throw new ParserException("cannot parse xml: " + bodyPeek, x);
            }
        };

        httpClient.getInputStream(callback, url.build(), httpReferer);

        return result.get();
    }

    protected QueryDeparturesResult queryDeparturesMobile(
            final String stationId, final @Nullable Date time,
            final int maxDepartures, final EquivalentStationsMode equivsMode,
            final Set<Product> products) throws IOException {
        final HttpUrl.Builder url = departureMonitorEndpoint.newBuilder();
        appendDepartureMonitorRequestParameters(url, stationId, time, maxDepartures,
                equivsMode == EquivalentStationsMode.KEEP_DISTINCT, products);
        final AtomicReference<QueryDeparturesResult> result = new AtomicReference<>();

        final HttpClient.Callback callback = (bodyPeek, body) -> {
            try {
                final XmlPullParser pp = parserFactory.newPullParser();
                pp.setInput(body.charStream());

                final Date now = new Date();
                final ResultHeader header = enterEfa(pp, null);
                final QueryDeparturesResult r = new QueryDeparturesResult(header);

                if (XmlPullUtil.optEnter(pp, "ers")) {
                    XmlPullUtil.enter(pp, "err");
                    final String mod = XmlPullUtil.valueTag(pp, "mod");
                    final String co = XmlPullUtil.valueTag(pp, "co");
                    XmlPullUtil.optValueTag(pp, "u", null);
                    XmlPullUtil.optValueTag(pp, "tx", null);
                    if ("-2000".equals(co)) { // STOP_INVALID
                        result.set(new QueryDeparturesResult(header, QueryDeparturesResult.Status.INVALID_STATION));
                    } else if ("-4050".equals(co)) { // NO_SERVINGLINES
                        result.set(r);
                    } else {
                        log.debug("EFA error: {} {}", co, mod);
                        result.set(new QueryDeparturesResult(header, QueryDeparturesResult.Status.SERVICE_DOWN));
                    }
                    XmlPullUtil.exit(pp, "err");
                    XmlPullUtil.exit(pp, "ers");
                } else if (XmlPullUtil.optEnter(pp, "dps")) {
                    final Calendar plannedDepartureTime = new GregorianCalendar(timeZone);
                    final Calendar predictedDepartureTime = new GregorianCalendar(timeZone);

                    while (XmlPullUtil.optEnter(pp, "dp")) {
                        // misc
                        /* final String stationName = */normalizeLocationName(XmlPullUtil.valueTag(pp, "n"));
                        /* final String gid = */XmlPullUtil.optValueTag(pp, "gid", null);
                        /* final String pgid = */XmlPullUtil.optValueTag(pp, "pgid", null);
                        /* final boolean isRealtime = */XmlPullUtil.valueTag(pp, "realtime").equals("1");
                        /* final String rts = */XmlPullUtil.optValueTag(pp, "rts", null);

                        XmlPullUtil.optSkip(pp, "dt");

                        // time
                        parseMobileSt(pp, plannedDepartureTime, predictedDepartureTime);

                        final LineDestinationAndCancelled parseMobileMResult = parseMobileM(pp, true);

                        XmlPullUtil.enter(pp, "r");
                        final String assignedId = XmlPullUtil.valueTag(pp, "id");
                        XmlPullUtil.valueTag(pp, "a");
                        final Position position = parsePosition(XmlPullUtil.optValueTag(pp, "pl", null));
                        XmlPullUtil.skipExit(pp, "r");

                        /* final Point positionCoordinate = */parseCoord(XmlPullUtil.optValueTag(pp, "c", null));

                        // TODO messages

                        StationDepartures stationDepartures = findStationDepartures(r.stationDepartures,
                                assignedId);
                        if (stationDepartures == null) {
                            stationDepartures = new StationDepartures(
                                    new Location(LocationType.STATION, assignedId),
                                    new ArrayList<>(maxDepartures), null);
                            r.stationDepartures.add(stationDepartures);
                        }

                        stationDepartures.departures.add(createDeparture(
                                now,
                                false,
                                PTDate.fromCalendar(plannedDepartureTime),
                                predictedDepartureTime.isSet(Calendar.HOUR_OF_DAY)
                                        ? PTDate.fromCalendar(predictedDepartureTime) : null,
                                position, null,
                                parseMobileMResult.line,
                                parseMobileMResult.destination,
                                false,
                                null,
                                null,
                                new EfaJourneyRef(
                                        parseMobileMResult.transportationId, stationId,
                                        parseMobileMResult.tripCode, plannedDepartureTime.getTime())));

                        XmlPullUtil.skipExit(pp, "dp");
                    }

                    XmlPullUtil.skipExit(pp, "dps");

                    result.set(r);
                } else {
                    result.set(new QueryDeparturesResult(header, QueryDeparturesResult.Status.INVALID_STATION));
                }
            } catch (final XmlPullParserException | ParserException x) {
                throw new ParserException("cannot parse xml: " + bodyPeek, x);
            }
        };

        httpClient.getInputStream(callback, url.build(), httpReferer);

        return result.get();
    }

    private static final Pattern P_MOBILE_M_SYMBOL = Pattern.compile("([^\\s]*)\\s+([^\\s]*)");

    private LineDestinationAndCancelled parseMobileM(final XmlPullParser pp, final boolean tyOrCo)
            throws XmlPullParserException, IOException {
        XmlPullUtil.enter(pp, "m");

        final String n = XmlPullUtil.optValueTag(pp, "n", null);
        final String productNu = XmlPullUtil.optValueTag(pp, "nu", null);
        XmlPullUtil.optValueTag(pp, "prid", null);
        final String ty = XmlPullUtil.valueTag(pp, "ty");

        final Line line;
        final Destination destination;
        String tripCode = null;
        String transportationId = null;
        if ("100".equals(ty) || "99".equals(ty)) {
            destination = null;
            line = Line.FOOTWAY;
        } else if ("105".equals(ty)) {
            destination = null;
            line = Line.TRANSFER;
        } else if ("98".equals(ty)) {
            destination = null;
            line = Line.SECURE_CONNECTION;
        } else if ("97".equals(ty)) {
            destination = null;
            line = Line.DO_NOT_CHANGE;
        } else {
            final String co = XmlPullUtil.valueTag(pp, "co");
            final String productType = tyOrCo ? ty : co;
            XmlPullUtil.optValueTag(pp, "prid", null);
            XmlPullUtil.optValueTag(pp, "trainType", null);
            final String destinationName = normalizeLocationName(XmlPullUtil.optValueTag(pp, "des", null));
            final String destID = XmlPullUtil.optValueTag(pp, "destID", null);
            destination = destinationName == null ? null : new Destination(destinationName, new Location(LocationType.DIRECTION, null, null, destinationName));
            XmlPullUtil.optValueTag(pp, "dy", null);
            final String de = XmlPullUtil.optValueTag(pp, "de", null);
            final String productName = n != null ? n : de;
            XmlPullUtil.optValueTag(pp, "routeDesc", null);
            tripCode = XmlPullUtil.optValueTag(pp, "tco", null);
            final String timetablePeriod = XmlPullUtil.optValueTag(pp, "timetablePeriod", null);
            final String realtime = XmlPullUtil.optValueTag(pp, "realtime", null);
            XmlPullUtil.enter(pp, "dv");
            XmlPullUtil.optValueTag(pp, "branch", null);
            final String lineIdLi = XmlPullUtil.valueTag(pp, "li");
            final String lineIdSu = XmlPullUtil.valueTag(pp, "su");
            final String lineIdPr = XmlPullUtil.valueTag(pp, "pr");
            final String lineIdDct = XmlPullUtil.valueTag(pp, "dct");
            final String lineIdNe = XmlPullUtil.valueTag(pp, "ne");
            final String tk = XmlPullUtil.optValueTag(pp, "tk", null);
            if (tk != null) tripCode = tk;
            transportationId = XmlPullUtil.valueTag(pp, "stateless");
            XmlPullUtil.skipExit(pp, "dv");
            final String lineId =  lineIdNe + ":" + lineIdLi + ":" + lineIdSu + ":" + lineIdDct + ":" + lineIdPr;

            final String symbol;
            if (productName != null && productNu == null)
                symbol = productName;
            else if (productName != null && productNu.endsWith(" " + productName))
                symbol = productNu.substring(0, productNu.length() - productName.length() - 1);
            else
                symbol = productNu;

            final String trainType;
            final String trainNum;
            final Matcher mSymbol = P_MOBILE_M_SYMBOL.matcher(symbol);
            if (mSymbol.matches()) {
                trainType = mSymbol.group(1);
                trainNum = mSymbol.group(2);
            } else {
                trainType = null;
                trainNum = null;
            }

            final String network = lineIdNe; // lineId.substring(0, lineId.indexOf(':'));
            final Line parsedLine = parseLine(lineId, network, productType, symbol, symbol, null, trainType, trainNum,
                    productName);
            line = newLine(parsedLine.id, parsedLine.operator, parsedLine.product, parsedLine.label,
                    lineStyle(parsedLine.operator, parsedLine.product, parsedLine.label, null));
        }

        XmlPullUtil.skipExit(pp, "m");

        return new LineDestinationAndCancelled(line, destination, false, transportationId, tripCode);
    }

    private void parseMobileSt(final XmlPullParser pp, final Calendar plannedDepartureTime,
            final Calendar predictedDepartureTime) throws XmlPullParserException, IOException {
        XmlPullUtil.enter(pp, "st");

        plannedDepartureTime.clear();
        ParserUtils.parseIsoDate(plannedDepartureTime, XmlPullUtil.valueTag(pp, "da"));
        ParserUtils.parseIsoTime(plannedDepartureTime, XmlPullUtil.valueTag(pp, "t"));

        predictedDepartureTime.clear();
        if (XmlPullUtil.test(pp, "rda")) {
            ParserUtils.parseIsoDate(predictedDepartureTime, XmlPullUtil.valueTag(pp, "rda"));
            ParserUtils.parseIsoTime(predictedDepartureTime, XmlPullUtil.valueTag(pp, "rt"));
        }

        XmlPullUtil.skipExit(pp, "st");
    }

    private StationDepartures findStationDepartures(final List<StationDepartures> stationDepartures, final String id) {
        for (final StationDepartures stationDeparture : stationDepartures)
            if (id.equals(stationDeparture.location.id))
                return stationDeparture;

        return null;
    }

    private Location processItdPointAttributes(final XmlPullParser pp) {
        final String id = XmlPullUtil.attr(pp, "stopID");

        String place = normalizeLocationName(XmlPullUtil.optAttr(pp, "locality", null));
        if (place == null)
            place = normalizeLocationName(XmlPullUtil.optAttr(pp, "place", null));

        String name = normalizeLocationName(XmlPullUtil.optAttr(pp, "nameWO", null));
        if (name == null)
            name = normalizeLocationName(XmlPullUtil.optAttr(pp, "name", null));

        final Point coord = processCoordAttr(pp);

        final String mode = XmlPullUtil.optAttr(pp, "mode", null);
        final Set<Product> products = parseProductList(mode);

        return new Location(LocationType.STATION, id, coord, place, name, products);
    }

    private boolean processItdDateTime(final XmlPullParser pp, final Calendar calendar)
            throws XmlPullParserException, IOException {
        XmlPullUtil.enter(pp);
        calendar.clear();
        final boolean success = processItdDate(pp, calendar);
        if (success)
            processItdTime(pp, calendar);
        XmlPullUtil.skipExit(pp);

        return success;
    }

    private boolean processItdDate(final XmlPullParser pp, final Calendar calendar)
            throws XmlPullParserException, IOException {
        XmlPullUtil.require(pp, "itdDate");
        final int year = XmlPullUtil.intAttr(pp, "year");
        final int month = XmlPullUtil.intAttr(pp, "month") - 1;
        final int day = XmlPullUtil.intAttr(pp, "day");
        final int weekday = XmlPullUtil.intAttr(pp, "weekday");
        XmlPullUtil.next(pp);

        if (weekday < 0)
            return false;
        if (year == 0)
            return false;
        if (year < 1900 || year > 2100)
            throw new InvalidDataException("invalid year: " + year);
        if (month < 0 || month > 11)
            throw new InvalidDataException("invalid month: " + month);
        if (day < 1 || day > 31)
            throw new InvalidDataException("invalid day: " + day);

        calendar.set(Calendar.YEAR, year);
        calendar.set(Calendar.MONTH, month);
        calendar.set(Calendar.DAY_OF_MONTH, day);
        return true;
    }

    private void processItdTime(final XmlPullParser pp, final Calendar calendar)
            throws XmlPullParserException, IOException {
        XmlPullUtil.require(pp, "itdTime");
        calendar.set(Calendar.HOUR_OF_DAY, XmlPullUtil.intAttr(pp, "hour"));
        calendar.set(Calendar.MINUTE, XmlPullUtil.intAttr(pp, "minute"));
        XmlPullUtil.next(pp);
    }

    private static class LineDestinationAndCancelled {
        public final Line line;
        public final Destination destination;
        public final boolean cancelled;
        public final String transportationId;
        public final String tripCode;

        public LineDestinationAndCancelled(
                final Line line, final Destination destination, final boolean cancelled,
                final String transportationId, final String tripCode) {
            this.line = line;
            this.destination = destination;
            this.cancelled = cancelled;
            this.transportationId = transportationId;
            this.tripCode = tripCode;
        }
    }

    private LineDestinationAndCancelled processItdServingLine(final XmlPullParser pp)
            throws XmlPullParserException, IOException {
        XmlPullUtil.require(pp, "itdServingLine");

        final String destinationName = normalizeLocationName(XmlPullUtil.optAttr(pp, "direction", null));
        final String destinationIdStr = XmlPullUtil.optAttr(pp, "destID", null);
        final String destinationId = !"-1".equals(destinationIdStr) ? destinationIdStr : null;
        final Destination destination;
        if (destinationName == null) {
            destination = null;
        } else if (destinationId == null) {
            destination = new Destination(
                    destinationName,
                    new Location(LocationType.DIRECTION, null, null, destinationName),
                    !isStationBoardDestinationCommonlyDirection());
        } else {
            destination = new Destination(
                    destinationName,
                    new Location(LocationType.STATION, destinationId, null, destinationName),
                    isStationBoardDestinationCommonlyDirection());
        }

        final String slMotType = XmlPullUtil.attr(pp, "motType");
        final String slSymbol = XmlPullUtil.optAttr(pp, "symbol", null);
        final String slNumber = XmlPullUtil.optAttr(pp, "number", null);
        final String slKey = XmlPullUtil.optAttr(pp, "key", null);
        final String slStateless = XmlPullUtil.optAttr(pp, "stateless", null);
        final String slTrainType = XmlPullUtil.optAttr(pp, "trainType", null);
        final String slTrainName = XmlPullUtil.optAttr(pp, "trainName", null);
        final String slTrainNum = XmlPullUtil.optAttr(pp, "trainNum", null);

        XmlPullUtil.enter(pp, "itdServingLine");
        String itdTrainName = null;
        String itdTrainType = null;
        String itdMessage = null;
        String itdDelay = null;
        if (XmlPullUtil.test(pp, "itdTrain")) {
            itdTrainName = XmlPullUtil.optAttr(pp, "name", null);
            itdTrainType = XmlPullUtil.optAttr(pp, "type", null);
            itdDelay = XmlPullUtil.optAttr(pp, "delay", null);
            XmlPullUtil.requireSkip(pp, "itdTrain");
        }
        if (XmlPullUtil.test(pp, "itdNoTrain")) {
            itdTrainName = XmlPullUtil.optAttr(pp, "name", null);
            itdTrainType = XmlPullUtil.optAttr(pp, "type", null);
            itdDelay = XmlPullUtil.optAttr(pp, "delay", null);
            if (!pp.isEmptyElementTag()) {
                final String text = XmlPullUtil.valueTag(pp, "itdNoTrain");
                if (itdTrainName != null && itdTrainName.toLowerCase().contains("ruf"))
                    itdMessage = text;
                else if (text != null && text.toLowerCase().contains("ruf"))
                    itdMessage = text;
            } else {
                XmlPullUtil.next(pp);
            }
        }

        XmlPullUtil.require(pp, "motDivaParams");
        final String divaNetwork = XmlPullUtil.optAttr(pp, "network", null);

        XmlPullUtil.skipExit(pp, "itdServingLine");

        final String trainType = ParserUtils.firstNotEmpty(slTrainType, itdTrainType);
        final String trainName = ParserUtils.firstNotEmpty(slTrainName, itdTrainName);
        final Line slLine = parseLine(slStateless, divaNetwork, slMotType, slSymbol, slNumber, slNumber, trainType,
                slTrainNum, trainName);

        final Line line = newLine(slLine.id, slLine.operator, slLine.product, slLine.label,
                lineStyle(slLine.operator, slLine.product, slLine.label, null), itdMessage);
        final boolean cancelled = "-9999".equals(itdDelay);
        return new LineDestinationAndCancelled(line, destination, cancelled, slStateless, slKey);
    }

    private static final Pattern P_STATION_NAME_WHITESPACE = Pattern.compile("\\s+");

    protected String normalizeLocationName(final String name) {
        if (name == null || name.isEmpty())
            return null;

        return P_STATION_NAME_WHITESPACE.matcher(name).replaceAll(" ");
    }

    // 0 train
    // 1 commuter railway
    // 2 underground train
    // 3 city rail
    // 4 tram
    // 5 city bus
    // 6 regional bus
    // 7 coach
    // 8 cable car
    // 9 Boat
    // 10 transit on demand
    // 11 other
    // 12 airplane
    // 13 regional train
    // 14 national train
    // 15 international train
    // 16 high-speed train
    // 17 rail replacement
    // 18 shuttle train
    // 19 Bürgerbus

    private static final Map<Product, List<Integer>> MAP_PRODUCT_TO_INTS = new HashMap<>();
    private static final Map<Integer, List<Product>> MAP_INT_TO_PRODUCTS = new HashMap<>();

    static {
        MAP_PRODUCT_TO_INTS.put(Product.HIGH_SPEED_TRAIN, List.of(0, 14, 15, 16));
        MAP_PRODUCT_TO_INTS.put(Product.REGIONAL_TRAIN, List.of(0, 13, 18));
        MAP_PRODUCT_TO_INTS.put(Product.SUBURBAN_TRAIN, List.of(1));
        MAP_PRODUCT_TO_INTS.put(Product.SUBWAY, List.of(2));
        MAP_PRODUCT_TO_INTS.put(Product.TRAM, List.of(3, 4));
        MAP_PRODUCT_TO_INTS.put(Product.BUS, List.of(5, 6, 17, 19));
        MAP_PRODUCT_TO_INTS.put(Product.REPLACEMENT_SERVICE, List.of(17));
        MAP_PRODUCT_TO_INTS.put(Product.ON_DEMAND, List.of(10));
        MAP_PRODUCT_TO_INTS.put(Product.COACH, List.of(7));
        MAP_PRODUCT_TO_INTS.put(Product.FERRY, List.of(9));
        MAP_PRODUCT_TO_INTS.put(Product.CABLECAR, List.of(8));

        MAP_INT_TO_PRODUCTS.put(0, List.of(Product.HIGH_SPEED_TRAIN, Product.REGIONAL_TRAIN));
        MAP_INT_TO_PRODUCTS.put(1, List.of(Product.SUBURBAN_TRAIN));
        MAP_INT_TO_PRODUCTS.put(2, List.of(Product.SUBWAY));
        MAP_INT_TO_PRODUCTS.put(3, List.of(Product.TRAM));
        MAP_INT_TO_PRODUCTS.put(4, List.of(Product.TRAM));
        MAP_INT_TO_PRODUCTS.put(5, List.of(Product.BUS));
        MAP_INT_TO_PRODUCTS.put(6, List.of(Product.BUS));
        MAP_INT_TO_PRODUCTS.put(7, List.of(Product.COACH));
        MAP_INT_TO_PRODUCTS.put(8, List.of(Product.CABLECAR));
        MAP_INT_TO_PRODUCTS.put(9, List.of(Product.FERRY));
        MAP_INT_TO_PRODUCTS.put(10, List.of(Product.ON_DEMAND));
        MAP_INT_TO_PRODUCTS.put(13, List.of(Product.REGIONAL_TRAIN));
        MAP_INT_TO_PRODUCTS.put(14, List.of(Product.HIGH_SPEED_TRAIN));
        MAP_INT_TO_PRODUCTS.put(15, List.of(Product.HIGH_SPEED_TRAIN));
        MAP_INT_TO_PRODUCTS.put(16, List.of(Product.HIGH_SPEED_TRAIN));
        MAP_INT_TO_PRODUCTS.put(17, List.of(Product.BUS, Product.REPLACEMENT_SERVICE));
        MAP_INT_TO_PRODUCTS.put(18, List.of(Product.REGIONAL_TRAIN));
        MAP_INT_TO_PRODUCTS.put(19, List.of(Product.BUS));
    }

    private Set<Product> parseProductList(final String sMode) {
        if (sMode == null)
            return null;
        final Set<Product> products = new HashSet<>();
        final String[] modes = sMode.split("[, ]+");
        for (final String mode : modes) {
            try {
                final int prodInt = Integer.parseInt(mode);
                final List<Product> intProds = MAP_INT_TO_PRODUCTS.get(prodInt);
                if (intProds != null)
                    products.addAll(intProds);
            } catch (final NumberFormatException nfe) {
                // ignore
            }
        }
        if (products.isEmpty())
            return null;
        return products;
    }

    @SuppressLint("DefaultLocale")
    protected void appendProductParameters(final HttpUrl.Builder url, final Set<Product> products) {
        if (products == null)
            return;

        url.addEncodedQueryParameter("includedMeans", "checkbox");

        final Set<Integer> integers = new HashSet<>();
        for (final Product p : products) {
            final List<Integer> ints = MAP_PRODUCT_TO_INTS.get(p);
            if (ints != null)
                integers.addAll(ints);
        }
        for (final Integer integer : integers)
            url.addEncodedQueryParameter(String.format("inclMOT_%d", integer), "on");

        // workaround for highspeed trains: fails when you want highspeed, but not regional
        if (useLineRestriction && !products.contains(Product.HIGH_SPEED_TRAIN))
            url.addEncodedQueryParameter("lineRestriction", "403"); // means: all but ice
    }

    protected void appendTripOptionsRequestParameters(
            final HttpUrl.Builder url, @Nullable TripOptions options
    ) throws ParserException {
        // to be overloaded in subclasses
    }

    protected void appendTripRequestParameters(
            final HttpUrl.Builder url,
            final Location from, final @Nullable Location via, final Location to,
            final Date time, final boolean dep,
            @Nullable TripOptions options, final boolean loadPath,
            final boolean later
    ) throws ParserException {
        appendCommonRequestParams(url, "XML", !statefulTripContextSupported);

        if (statefulTripContextSupported) {
            url.addEncodedQueryParameter("sessionID", "0");
            url.addEncodedQueryParameter("requestID", "0");
//        } else {
//            url.addEncodedQueryParameter("calcOneDirection", "0"); // 0=enable one trip extra in opposite time-direction
//            url.addEncodedQueryParameter("command", later ? "tripNext" : "tripPrev");
        }

        url.addEncodedQueryParameter("calcNumberOfTrips", Integer.toString(numTripsRequested));

        appendCommonTripRequestParams(url, loadPath);

        appendLocationParams(url, from, "origin");
        appendLocationParams(url, to, "destination");
        if (via != null)
            appendLocationParams(url, via, "via");

        appendItdDateTimeParameters(url, time);

        url.addEncodedQueryParameter("itdTripDateTimeDepArr", dep ? "dep" : "arr");

        url.addEncodedQueryParameter("ptOptionsActive", "1"); // enable public transport options
        url.addEncodedQueryParameter("itOptionsActive", "1"); // enable individual transport options
        url.addEncodedQueryParameter("calcMonoTrip", "0"); // disable walk-only

        if (options == null)
            options = new TripOptions();

        if (options.optimize == Optimize.LEAST_DURATION)
            url.addEncodedQueryParameter("routeType", "LEASTTIME");
        else if (options.optimize == Optimize.LEAST_CHANGES)
            url.addEncodedQueryParameter("routeType", "LEASTINTERCHANGE");
        else if (options.optimize == Optimize.LEAST_WALKING)
            url.addEncodedQueryParameter("routeType", "LEASTWALKING");
        else if (options.optimize != null)
            log.info("Cannot handle " + options.optimize + ", ignoring.");

        url.addEncodedQueryParameter("changeSpeed", WALKSPEED_MAP.get(options.walkSpeed));

        if (options.accessibility == Accessibility.BARRIER_FREE)
            url.addEncodedQueryParameter("imparedOptionsActive", "1").addEncodedQueryParameter("wheelchair", "on")
                    .addEncodedQueryParameter("noSolidStairs", "on");
        else if (options.accessibility == Accessibility.LIMITED)
            url.addEncodedQueryParameter("imparedOptionsActive", "1").addEncodedQueryParameter("wheelchair", "on")
                    .addEncodedQueryParameter("lowPlatformVhcl", "on").addEncodedQueryParameter("noSolidStairs", "on");

        appendProductParameters(url, options.products);
        appendTripOptionsRequestParameters(url, options);

        if (useProxFootSearch) { // walk if it makes journeys quicker
            url.addEncodedQueryParameter("useProxFootSearch", "1");
            url.addEncodedQueryParameter("useProxFootSearchOrigin", "1");
            url.addEncodedQueryParameter("useProxFootSearchDestination", "1");
        }
        if (allInterchangesAsLegs)
            url.addEncodedQueryParameter("allInterchangesAsLegs", "1"); // force output walk legs
        url.addEncodedQueryParameter("trITMOTvalue100", "10"); // maximum time to walk to first or from last
                                                               // stop

        if (options.flags != null) {
            if (options.flags.contains(TripFlag.DIRECT))
                url.addEncodedQueryParameter("maxChanges", "0");
            if (options.flags.contains(TripFlag.BIKE))
                url.addEncodedQueryParameter("bikeTakeAlong", "1");
        }

        url.addEncodedQueryParameter("locationServerActive", "1");
        url.addEncodedQueryParameter("useRealtime", "1");
        url.addEncodedQueryParameter("nextDepsPerLeg", "1"); // next departure in case previous was missed
    }

    public static class EfaJourneyRef extends JourneyRef {
        private static final long serialVersionUID = -368229817892222104L;

        public final String transportationID;
        public final String stopID;
        public final String tripCode;
        public final Date targetTime;

        public EfaJourneyRef(
                final String transportationID,
                final String stopID,
                final String tripCode,
                final Date targetTime) {
            this.transportationID = transportationID;
            this.stopID = stopID;
            this.tripCode = tripCode;
            this.targetTime = targetTime;
        }

        private String uniqueId;

        @Override
        public String getUniqueId() {
            if (uniqueId == null) {
//                uniqueId = transportationID + "~" + stopID + "~" + tripCode + "~" + targetTime.getTime();
                uniqueId = transportationID + "~" + tripCode;
            }
            return uniqueId;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) return true;
            if (!(o instanceof EfaJourneyRef)) return false;
            final EfaJourneyRef that = (EfaJourneyRef) o;
            return Objects.equals(transportationID, that.transportationID)
//                    && Objects.equals(stopID, that.stopID)
//                    && Objects.equals(targetTime, that.targetTime)
                    && Objects.equals(tripCode, that.tripCode);
        }

        @Override
        public int hashCode() {
//            return Objects.hash(transportationID, stopID, tripCode, targetTime);
            return Objects.hash(transportationID, tripCode);
        }
    }

    @Override
    public QueryJourneyResult queryJourney(
            final JourneyRef journeyRef,
            final boolean splitSubJourneys,
            final boolean loadPath) throws IOException {
        return queryJourneyUsingTripStopTimes((EfaJourneyRef) journeyRef, loadPath);
    }

    private void appendTripStopTimesRequestParameters(
            final HttpUrl.Builder url, final EfaJourneyRef journeyRef) {
        appendCommonRequestParams(url, "XML", true);
        url.addEncodedQueryParameter("line", journeyRef.transportationID);
        url.addEncodedQueryParameter("tripCode", journeyRef.tripCode);
        url.addEncodedQueryParameter("stopID", journeyRef.stopID);
        url.addEncodedQueryParameter("tStOTType", "ALL");
        url.addEncodedQueryParameter("useRealtime", "1");
        appendDateTimeParameters(url, journeyRef.targetTime, "date", "time");
    }

    public QueryJourneyResult queryJourneyUsingTripStopTimes(
            final EfaJourneyRef journeyRef,
            final boolean loadPath) throws IOException {
        final HttpUrl.Builder url = tripStopTimesEndpoint.newBuilder();
        appendCommonTripRequestParams(url, loadPath);
        appendTripStopTimesRequestParameters(url, journeyRef);
        final AtomicReference<QueryJourneyResult> result = new AtomicReference<>();

        final HttpClient.Callback callback = (bodyPeek, body) -> {
            try {
                result.set(queryJourneyUsingTripStopTimes(url.build(), body.charStream(), journeyRef));
            } catch (final XmlPullParserException | ParserException x) {
                throw new ParserException("cannot parse xml: " + bodyPeek, x);
            } catch (final RuntimeException x) {
                throw new RuntimeException("uncategorized problem while processing " + url, x);
            }
        };

        httpClient.getInputStream(callback, url.build(), httpRefererTrip);

        return result.get();
    }

    protected QueryJourneyResult queryJourneyUsingTripStopTimes(
            final HttpUrl url, final Reader reader,
            final EfaJourneyRef journeyRef)
            throws XmlPullParserException, IOException {
// java.io.BufferedReader bufferedReader = new java.io.BufferedReader(reader);
// bufferedReader.mark(1000000);
// String s;
// StringBuilder b = new StringBuilder();
// while ((s = bufferedReader.readLine()) != null) b.append(s);
// s = b.toString();
// bufferedReader.reset();
        final XmlPullParser pp = parserFactory.newPullParser();
// pp.setInput(bufferedReader);
        pp.setInput(reader);

        final Date now = new Date();
        final ResultHeader header = enterItdRequest(pp, null);

        XmlPullUtil.require(pp, "itdTripStopTimesRequest");
        final String requestId = XmlPullUtil.attr(pp, "requestID");
        XmlPullUtil.enter(pp, "itdTripStopTimesRequest");

        final Calendar calendar = new GregorianCalendar(timeZone);

        XmlPullUtil.optSkip(pp, "itdVehicleCallAtStop");

        XmlPullUtil.test(pp, "itdMeansOfTransport");
        final String itdMeansOfTransportProductName = XmlPullUtil.optAttr(pp, "productName", null);
        final int itdMeansOfTransportType = XmlPullUtil.intAttr(pp, "type");
        final String destinationName = normalizeLocationName(XmlPullUtil.optAttr(pp, "destination", null));
        final String destinationId = XmlPullUtil.optAttr(pp, "destID", null);
        final Location destination;
        if (destinationId != null)
            destination = new Location(LocationType.DIRECTION, destinationId, null, destinationName);
        else if (destinationId == null && destinationName != null)
            destination = new Location(LocationType.DIRECTION, null, null, destinationName);
        else
            destination = null;

        final String motSymbol = XmlPullUtil.optAttr(pp, "symbol", null);
        final String motType = XmlPullUtil.optAttr(pp, "motType", null);
        final String motShortName = XmlPullUtil.optAttr(pp, "shortname", null);
        final String motName = XmlPullUtil.optAttr(pp, "name", null);
        final String motTrainName = XmlPullUtil.optAttr(pp, "trainName", null);
        final String motTrainType = XmlPullUtil.optAttr(pp, "trainType", null);

        XmlPullUtil.enter(pp, "itdMeansOfTransport");

        XmlPullUtil.require(pp, "motDivaParams");
        final String divaNetwork = XmlPullUtil.attr(pp, "network");
        final String divaLine = XmlPullUtil.attr(pp, "line");
        final String divaSupplement = XmlPullUtil.optAttr(pp, "supplement", "");
        final String divaDirection = XmlPullUtil.attr(pp, "direction");
        final String divaProject = XmlPullUtil.optAttr(pp, "project", "");
        final String lineId = divaNetwork + ':' + divaLine + ':' + divaSupplement + ':' + divaDirection + ':'
                + divaProject;
        XmlPullUtil.skipExit(pp, "itdMeansOfTransport");

        final Line line;
        if ("AST".equals(motSymbol))
            line = newLine(null, divaNetwork, Product.BUS, "AST");
        else
            line = parseLine(lineId, divaNetwork, motType, motSymbol, motShortName, motName, motTrainType, motShortName,
                    motTrainName);
        final Set<Line.Attr> lineAttrs = new HashSet<>();
        final Line styledLine = new Line(
                network, line.id, line.operator, line.product, line.label, null,
                lineStyle(line.operator, line.product, line.label, null), lineAttrs, null);

        final List<Stop> intermediateStops = processItdPoints(now, pp, calendar, null, null);

        final int size = intermediateStops.size();
        if (size == 0) {
            // no points, then the journey does not exist any more
            return new QueryJourneyResult(header, QueryJourneyResult.Status.NO_JOURNEY);
        }

        final Stop departureStop = intermediateStops.get(0);
        final Stop arrivalStop = intermediateStops.get(size - 1);
        intermediateStops.remove(size - 1);
        intermediateStops.remove(0);

        final String message = null;
        final Trip.Public journeyLeg = new Trip.Public(styledLine,
                new Destination(destinationName, destination != null ? destination : arrivalStop.location),
                departureStop, arrivalStop, intermediateStops, message, journeyRef);
        return new QueryJourneyResult(header, url.toString(), journeyRef, journeyLeg);
    }

    protected QueryJourneyResult queryJourneyMobile(
            final EfaJourneyRef journeyRef,
            final boolean loadPath) throws IOException {
        return queryJourneyMobileUsingStopSeqCoord(journeyRef, loadPath);
    }

    protected QueryJourneyResult queryJourneyMobileUsingStopSeqCoord(
            final EfaJourneyRef journeyRef,
            final boolean loadPath) throws IOException {
        final HttpUrl.Builder url = stopSeqCoordEndpoint.newBuilder();
        appendCommonTripRequestParams(url, loadPath);
        appendTripStopTimesRequestParameters(url, journeyRef);
        final AtomicReference<QueryJourneyResult> result = new AtomicReference<>();

        final HttpClient.Callback callback = (bodyPeek, body) -> {
            try {
                result.set(queryJourneyMobileUsingStopSeqCoord(url.build(), body.charStream(), journeyRef));
            } catch (final XmlPullParserException | ParserException x) {
                throw new ParserException("cannot parse xml: " + bodyPeek, x);
            } catch (final RuntimeException x) {
                throw new RuntimeException("uncategorized problem while processing " + url, x);
            }
        };

        httpClient.getInputStream(callback, url.build(), httpRefererTrip);

        return result.get();
    }

    private static final Pattern P_STOPSEQ_DATETIME = Pattern.compile("(\\d{4})(\\d{2})(\\d{2}) (\\d{2}):(\\d{2})");

    public static PTDate parseStopSeqDateTime(
            final CharSequence str,
            final Calendar calendar
    ) throws ParserException {
        if (str == null || str.equals("000-01 00:00")) return null;
        final Matcher mIso = P_STOPSEQ_DATETIME.matcher(str);
        if (mIso.matches()) {
            calendar.set(Calendar.YEAR, Integer.parseInt(mIso.group(1)));
            calendar.set(Calendar.MONTH, Integer.parseInt(mIso.group(2)) - 1);
            calendar.set(Calendar.DAY_OF_MONTH, Integer.parseInt(mIso.group(3)));
            calendar.set(Calendar.HOUR_OF_DAY, Integer.parseInt(mIso.group(4)));
            calendar.set(Calendar.MINUTE, Integer.parseInt(mIso.group(5)));
            calendar.set(Calendar.SECOND, 0);
            calendar.set(Calendar.MILLISECOND, 0);
            return PTDate.fromCalendar(calendar);
        }

        throw new ParserException("cannot parse: '" + str + "'");
    }

    private QueryJourneyResult queryJourneyMobileUsingStopSeqCoord(
            final HttpUrl url, final Reader reader, final EfaJourneyRef journeyRef
    ) throws IOException, XmlPullParserException {
// java.io.BufferedReader bufferedReader = new java.io.BufferedReader(reader);
// bufferedReader.mark(1000000);
// String sx;
// StringBuilder b = new StringBuilder();
// while ((sx = bufferedReader.readLine()) != null) b.append(sx);
// sx = b.toString();
// bufferedReader.reset();
        final XmlPullParser pp = parserFactory.newPullParser();
// pp.setInput(bufferedReader);
        pp.setInput(reader);

        final Date now = new Date();
        final ResultHeader header = enterEfa(pp, null);
        XmlPullUtil.optSkip(pp, "msgs");

        final Calendar calendar = new GregorianCalendar(timeZone);

        XmlPullUtil.require(pp, "stopSeqCoords");
        XmlPullUtil.enter(pp, "stopSeqCoords");
        XmlPullUtil.enter(pp, "params");

        final List<Stop> intermediateStops = new LinkedList<>();

        XmlPullUtil.enter(pp, "stopSeq");
        while (XmlPullUtil.optEnter(pp, "p")) {
            final String name = XmlPullUtil.valueTag(pp, "n");
            XmlPullUtil.optValueTag(pp, "nameWO", null);

            XmlPullUtil.enter(pp, "r");
            final String id = XmlPullUtil.valueTag(pp, "id");
            XmlPullUtil.optValueTag(pp, "gid", null);
            XmlPullUtil.optValueTag(pp, "pgid", null);
            XmlPullUtil.optValueTag(pp, "a", null);
            final String place = normalizeLocationName(XmlPullUtil.optValueTag(pp, "pc", null));
            XmlPullUtil.optValueTag(pp, "pid", null);
            final Position position = parsePosition(XmlPullUtil.optValueTag(pp, "pl", null));
            XmlPullUtil.optValueTag(pp, "divaPl", null);
            XmlPullUtil.optValueTag(pp, "omc", null);
            final Point coord = parseCoord(XmlPullUtil.optValueTag(pp, "c", null));
            final PTDate plannedArrival = parseStopSeqDateTime(XmlPullUtil.optValueTag(pp, "arrDateTime", null), calendar);
            final int arrivalDelay = Integer.parseInt(XmlPullUtil.optValueTag(pp, "arrDelay", "0"));
            final PTDate predictedArrival = plannedArrival == null ? null
                    : new PTDate(plannedArrival.getTime() + arrivalDelay * 60000L, plannedArrival.getOffset());
            final String arrValid = XmlPullUtil.optValueTag(pp, "arrValid", null);
            final boolean arrivalCancelled = false;
            final String depDateTime = XmlPullUtil.optValueTag(pp, "depDateTime", null);
            final PTDate plannedDeparture;
            final PTDate predictedDeparture;
            final int departureDelay;
            final boolean departureCancelled;
            if (depDateTime == null) {
                plannedDeparture = plannedArrival;
                predictedDeparture = predictedArrival;
                departureDelay = arrivalDelay;
                departureCancelled = arrivalCancelled;
            } else {
                plannedDeparture = parseStopSeqDateTime(depDateTime, calendar);
                departureDelay = Integer.parseInt(XmlPullUtil.optValueTag(pp, "depDelay", "0"));
                predictedDeparture = plannedDeparture == null ? null
                        : new PTDate(plannedDeparture.getTime() + departureDelay * 60000L, plannedDeparture.getOffset());
                final String depValid = XmlPullUtil.optValueTag(pp, "depValid", null);
                departureCancelled = false;
            }

            XmlPullUtil.skipExit(pp, "r");

            final Location location = new Location(LocationType.STATION, id, coord, place, name);

            if (plannedArrival != null || plannedDeparture != null) {
                // only add if there is at least one time, else skip passing station
                final Stop stop = createStop(now, location,
                        plannedArrival, predictedArrival, position, null, arrivalCancelled,
                        plannedDeparture, predictedDeparture, position, null, departureCancelled);
                intermediateStops.add(stop);
            }

            XmlPullUtil.skipExit(pp, "p");
        }
        XmlPullUtil.skipExit(pp, "stopSeq");

        final int size = intermediateStops.size();
        final Stop departureStop = intermediateStops.get(0);
        final Stop arrivalStop = intermediateStops.get(size - 1);
        intermediateStops.remove(size - 1);
        intermediateStops.remove(0);

        final LineDestinationAndCancelled parseMobileMResult = parseMobileM(pp, false);

        final String message = null;
        final Trip.Public journeyLeg = new Trip.Public(parseMobileMResult.line,
                new Destination(null, arrivalStop.location),
                departureStop, arrivalStop, intermediateStops, message, journeyRef);
        return new QueryJourneyResult(header, url.toString(), journeyRef, journeyLeg);
    }

    private void appendCommonTripRequestParams(final HttpUrl.Builder url, final boolean loadPath) {
        url.addEncodedQueryParameter("coordListOutputFormat", useStringCoordListOutputFormat ? "string" : "list");

        final String loadPathValue = loadPath ? "1" : "0";
        url.addEncodedQueryParameter("genC", loadPathValue);
        url.addEncodedQueryParameter("genP", loadPathValue);
        url.addEncodedQueryParameter("genMaps", "0");
    }

    @Override
    public QueryTripsResult queryTrips(
            final Location from, final @Nullable Location via, final Location to,
            final Date date, final boolean dep, final @Nullable TripOptions options,
            final boolean loadPath) throws IOException {
        return doQueryTrips(false, from, via, to, date, dep, options, loadPath);
    }

    protected QueryTripsResult queryTripsMobile(
            final Location from, final @Nullable Location via, final Location to,
            final Date date, final boolean dep, final @Nullable TripOptions options,
            final boolean loadPath) throws IOException {
        return doQueryTrips(true, from, via, to, date, dep, options, loadPath);
    }

    private QueryTripsResult doQueryTrips(
            final boolean modeMobile,
            final Location from, final @Nullable Location via, final Location to,
            final Date date, final boolean dep, final @Nullable TripOptions options,
            final boolean loadPath) throws IOException {
        final EfaQueryTripsContext queryTripsContext = buildQueryTripsContext(from, via, to, dep, options);
        return doQueryTrips(modeMobile, from, via, to, date, dep, options, loadPath, dep, queryTripsContext);
    }

    private QueryTripsResult doQueryTrips(
            final boolean modeMobile,
            final Location from, final @Nullable Location via, final Location to,
            final Date date, final boolean dep, final @Nullable TripOptions options,
            final boolean loadPath,
            final boolean later,
            final EfaQueryTripsContext queryTripsContext) throws IOException {
        final HttpUrl.Builder builder = tripEndpoint.newBuilder();
        appendTripRequestParameters(builder, from, via, to, date, dep, options, loadPath, later);
        final HttpUrl url = builder.build();

        final AtomicReference<QueryTripsResult> result = new AtomicReference<>();
        httpClient.getInputStream((bodyPeek, body) -> {
            try {
                result.set(modeMobile
                        ? doQueryTripsMobile(url, from, via, to, body.charStream(), loadPath, later, queryTripsContext)
                        : doQueryTrips(url, body.charStream(), loadPath, later, queryTripsContext));
            } catch (final XmlPullParserException | ParserException x) {
                throw new ParserException("cannot parse xml: " + bodyPeek, x);
            } catch (final RuntimeException x) {
                throw new RuntimeException("uncategorized problem while processing " + url, x);
            }
        }, url, httpRefererTrip, 30);

        return result.get();
    }

    @Override
    public QueryTripsResult queryMoreTrips(
            final QueryTripsContext context, final boolean later,
            final boolean loadPath) throws IOException {
        return doQueryMoreTrips(false, context, later, loadPath);
    }

    protected QueryTripsResult queryMoreTripsMobile(
            final QueryTripsContext context, final boolean later,
            final boolean loadPath) throws IOException {
        return doQueryMoreTrips(true, context, later, loadPath);
    }

    private QueryTripsResult doQueryMoreTrips(
            final boolean modeMobile,
            final QueryTripsContext context, final boolean later,
            final boolean loadPath) throws IOException {
        if (statefulTripContextSupported)
            return statefulQueryMoreTrips(modeMobile, (StatefulQueryTripsContext) context, later, loadPath);

        final StatelessQueryTripsContext ctx = (StatelessQueryTripsContext) context;
        final Date date;
        final boolean dep;
        if (later) {
            date = new Date(ctx.latestTime.getTime() + Constants.MINUTE_IN_MILLIS);
            dep = true;
        } else {
            date = new Date(ctx.earliestTime.getTime() - Constants.MINUTE_IN_MILLIS);
            dep = false;
        }
        return doQueryTrips(modeMobile,
                ctx.from, ctx.via, ctx.to,
                date,
                dep,
                ctx.options,
                loadPath,
                later,
                new StatelessQueryTripsContext(ctx, dep));
    }

    private QueryTripsResult statefulQueryMoreTrips(
            final boolean modeMobile,
            final StatefulQueryTripsContext context, final boolean later,
            final boolean loadPath) throws IOException {
        final HttpUrl.Builder builder = tripEndpoint.newBuilder();
        appendCommonRequestParams(builder, "XML", false);
        final String sessionId = context.getSessionId();
        final String requestId = context.getNextRequestId();
        log.debug("requesting more trips for sessionId={} requestId={}", sessionId, requestId);
        builder.addEncodedQueryParameter("sessionID", sessionId);
        builder.addEncodedQueryParameter("requestID", requestId);
        builder.addEncodedQueryParameter("command", later ? "tripNext" : "tripPrev");
        builder.addEncodedQueryParameter("calcNumberOfTrips", Integer.toString(numTripsRequested));
        appendCommonTripRequestParams(builder, loadPath);
        final HttpUrl url = builder.build();

        final EfaQueryTripsContext newContext = new StatefulQueryTripsContext();

        final AtomicReference<QueryTripsResult> result = new AtomicReference<>();
        httpClient.getInputStream((bodyPeek, body) -> {
            try {
                result.set(modeMobile
                        ? doQueryTripsMobile(url, null, null, null, body.charStream(), loadPath, later, newContext)
                        : doQueryTrips(url, body.charStream(), loadPath, later, newContext));
            } catch (final XmlPullParserException | ParserException x) {
                throw new ParserException("cannot parse xml: " + bodyPeek, x);
            } catch (final RuntimeException x) {
                throw new RuntimeException("uncategorized problem while processing " + url, x);
            }
        }, url, httpRefererTrip, 30);

        return result.get();
    }

    private QueryTripsResult doQueryTrips(
            final HttpUrl url, final Reader reader,
            final boolean loadPath,
            final boolean later,
            EfaQueryTripsContext queryTripsContext
    ) throws XmlPullParserException, IOException {
// final java.io.BufferedReader bufferedReader = new java.io.BufferedReader(reader);
// bufferedReader.mark(1000000);
// String s;
// final StringBuilder b = new StringBuilder();
// while ((s = bufferedReader.readLine()) != null) b.append(s);
// s = b.toString();
// bufferedReader.reset();
        final XmlPullParser pp = parserFactory.newPullParser();
// pp.setInput(bufferedReader);
        pp.setInput(reader);

        final Date now = new Date();
        final SessionContext sessionContext = new SessionContext();
        final ResultHeader header = enterItdRequest(pp, sessionContext);

        XmlPullUtil.require(pp, "itdTripRequest");
        sessionContext.requestId = XmlPullUtil.attr(pp, "requestID");
        log.debug("returns sessionId={} requestId={}", sessionContext.sessionId, sessionContext.requestId);
        queryTripsContext.setSession(sessionContext);
        XmlPullUtil.enter(pp, "itdTripRequest");

        while (XmlPullUtil.test(pp, "itdMessage")) {
            final int code = XmlPullUtil.intAttr(pp, "code");
            if (code == -4000) // no trips
                return new QueryTripsResult(header, QueryTripsResult.Status.NO_TRIPS);
            XmlPullUtil.next(pp);
        }
        XmlPullUtil.optSkip(pp, "itdPrintConfiguration");
        XmlPullUtil.optSkip(pp, "itdAddress");

        List<Location> ambiguousFrom = null, ambiguousTo = null, ambiguousVia = null;
        Location from = null, via = null, to = null;

        while (XmlPullUtil.test(pp, "itdOdv")) {
            final String usage = XmlPullUtil.attr(pp, "usage");

            final List<Location> locations = new ArrayList<>();
            final String nameState = processItdOdv(pp, usage, (nameState1, location, matchQuality) -> locations.add(location));

            if ("list".equals(nameState)) {
                if ("origin".equals(usage))
                    ambiguousFrom = locations;
                else if ("via".equals(usage))
                    ambiguousVia = locations;
                else if ("destination".equals(usage))
                    ambiguousTo = locations;
                else
                    throw new InvalidDataException("unknown usage: " + usage);
            } else if ("identified".equals(nameState)) {
                if ("origin".equals(usage))
                    from = locations.get(0);
                else if ("via".equals(usage))
                    via = locations.get(0);
                else if ("destination".equals(usage))
                    to = locations.get(0);
                else
                    throw new InvalidDataException("unknown usage: " + usage);
            } else if ("notidentified".equals(nameState)) {
                if ("origin".equals(usage))
                    return new QueryTripsResult(header, QueryTripsResult.Status.UNKNOWN_FROM);
                else if ("via".equals(usage))
                    return new QueryTripsResult(header, QueryTripsResult.Status.UNKNOWN_VIA);
                else if ("destination".equals(usage))
                    return new QueryTripsResult(header, QueryTripsResult.Status.UNKNOWN_TO);
                else
                    throw new InvalidDataException("unknown usage: " + usage);
            }
        }

        if (ambiguousFrom != null || ambiguousTo != null || ambiguousVia != null)
            return new QueryTripsResult(header, ambiguousFrom, ambiguousVia, ambiguousTo);

        XmlPullUtil.optSkip(pp, "itdAddOdvSeq");
        XmlPullUtil.enter(pp, "itdTripDateTime");
        XmlPullUtil.enter(pp, "itdDateTime");
        XmlPullUtil.require(pp, "itdDate");
        if (XmlPullUtil.optEnter(pp, "itdDate")) {
            if (XmlPullUtil.test(pp, "itdMessage")) {
                final String message = XmlPullUtil.nextText(pp, null, "itdMessage");

                if ("invalid date".equals(message))
                    return new QueryTripsResult(header, QueryTripsResult.Status.INVALID_DATE);
                else
                    throw new InvalidDataException("unknown message: " + message);
            }
            XmlPullUtil.skipExit(pp, "itdDate");
        }
        XmlPullUtil.skipExit(pp, "itdDateTime");
        XmlPullUtil.skipExit(pp, "itdTripDateTime");

        XmlPullUtil.requireSkip(pp, "itdTripOptions");
        XmlPullUtil.optSkipMultiple(pp, "omcTaxi");

        final List<Trip> trips = new ArrayList<>();

        XmlPullUtil.require(pp, "itdItinerary");
        if (XmlPullUtil.optEnter(pp, "itdItinerary")) {
            XmlPullUtil.optSkip(pp, "itdLegTTs");

            if (XmlPullUtil.optEnter(pp, "itdRouteList")) {
                final Calendar calendar = new GregorianCalendar(timeZone);

                while (XmlPullUtil.test(pp, "itdRoute")) {
                    final String tripId;
                    if (useRouteIndexAsTripId) {
                        final String routeIndex = XmlPullUtil.optAttr(pp, "routeIndex", null);
                        final String routeTripIndex = XmlPullUtil.optAttr(pp, "routeTripIndex", null);
                        tripId = Stream.of(routeIndex, routeTripIndex)
                                        .filter(Objects::nonNull)
                                        .map(Object::toString)
                                        .collect(Collectors.collectingAndThen(Collectors.joining("-"), id -> !id.isEmpty() ? id : null));
                    } else {
                        tripId = null;
                    }
                    final int numChanges = XmlPullUtil.intAttr(pp, "changes");
                    XmlPullUtil.enter(pp, "itdRoute");

                    XmlPullUtil.optSkipMultiple(pp, "itdDateTime");
                    XmlPullUtil.optSkip(pp, "itdMapItemList");

                    XmlPullUtil.enter(pp, "itdPartialRouteList");
                    final List<Trip.Leg> legs = new LinkedList<>();
                    Location firstDepartureLocation = null;
                    Location lastArrivalLocation = null;

                    boolean cancelled = false;

                    while (XmlPullUtil.test(pp, "itdPartialRoute")) {
                        final String itdPartialRouteType = XmlPullUtil.attr(pp, "type");
                        final int distance = XmlPullUtil.optIntAttr(pp, "distance", 0);
                        XmlPullUtil.enter(pp, "itdPartialRoute");

                        XmlPullUtil.test(pp, "itdPoint");
                        if (!"departure".equals(XmlPullUtil.attr(pp, "usage")))
                            throw new InvalidDataException();
                        final Location departureLocation = processItdPointAttributes(pp);
                        if (firstDepartureLocation == null)
                            firstDepartureLocation = departureLocation;
                        final Position departurePosition = parsePosition(XmlPullUtil.optAttr(pp, "platformName", null));
                        XmlPullUtil.enter(pp, "itdPoint");
                        XmlPullUtil.optSkip(pp, "itdMapItemList");
                        XmlPullUtil.require(pp, "itdDateTime");
                        processItdDateTime(pp, calendar);
                        final PTDate departureTime = PTDate.fromCalendar(calendar);
                        final PTDate departureTargetTime;
                        if (XmlPullUtil.test(pp, "itdDateTimeTarget")) {
                            processItdDateTime(pp, calendar);
                            departureTargetTime = PTDate.fromCalendar(calendar);
                        } else {
                            departureTargetTime = null;
                        }
                        XmlPullUtil.skipExit(pp, "itdPoint");

                        XmlPullUtil.test(pp, "itdPoint");
                        if (!"arrival".equals(XmlPullUtil.attr(pp, "usage")))
                            throw new InvalidDataException();
                        final Location arrivalLocation = processItdPointAttributes(pp);
                        lastArrivalLocation = arrivalLocation;
                        final Position arrivalPosition = parsePosition(XmlPullUtil.optAttr(pp, "platformName", null));
                        XmlPullUtil.enter(pp, "itdPoint");
                        XmlPullUtil.optSkip(pp, "itdMapItemList");
                        XmlPullUtil.require(pp, "itdDateTime");
                        processItdDateTime(pp, calendar);
                        final PTDate arrivalTime = PTDate.fromCalendar(calendar);
                        final PTDate arrivalTargetTime;
                        if (XmlPullUtil.test(pp, "itdDateTimeTarget")) {
                            processItdDateTime(pp, calendar);
                            arrivalTargetTime = PTDate.fromCalendar(calendar);
                        } else {
                            arrivalTargetTime = null;
                        }
                        XmlPullUtil.skipExit(pp, "itdPoint");

                        XmlPullUtil.test(pp, "itdMeansOfTransport");

                        final String itdMeansOfTransportProductName = XmlPullUtil.optAttr(pp, "productName", null);
                        final int itdMeansOfTransportType = XmlPullUtil.intAttr(pp, "type");

                        if (itdMeansOfTransportType <= 16) {
                            cancelled |= processPublicLeg(now, pp, legs, calendar, departureTime, departureTargetTime,
                                    departureLocation, departurePosition, arrivalTime, arrivalTargetTime,
                                    arrivalLocation, arrivalPosition);
                        } else if (itdMeansOfTransportType == 97
                                && "nicht umsteigen".equals(itdMeansOfTransportProductName)) {
                            // ignore
                            XmlPullUtil.enter(pp, "itdMeansOfTransport");
                            XmlPullUtil.skipExit(pp, "itdMeansOfTransport");
                        } else if (itdMeansOfTransportType == 98
                                && "gesicherter Anschluss".equals(itdMeansOfTransportProductName)) {
                            // ignore
                            XmlPullUtil.enter(pp, "itdMeansOfTransport");
                            XmlPullUtil.skipExit(pp, "itdMeansOfTransport");
                        } else if (itdMeansOfTransportType == 99 && "Fussweg".equals(itdMeansOfTransportProductName)) {
                            processIndividualLeg(pp, legs, Trip.Individual.Type.WALK, distance, departureTime,
                                    departureLocation, arrivalTime, arrivalLocation);
                        } else if (itdMeansOfTransportType == 100 && (itdMeansOfTransportProductName == null
                                || "Fussweg".equals(itdMeansOfTransportProductName))) {
                            processIndividualLeg(pp, legs, Trip.Individual.Type.WALK, distance, departureTime,
                                    departureLocation, arrivalTime, arrivalLocation);
                        } else if (itdMeansOfTransportType == 105 && "Taxi".equals(itdMeansOfTransportProductName)) {
                            processIndividualLeg(pp, legs, Trip.Individual.Type.CAR, distance, departureTime,
                                    departureLocation, arrivalTime, arrivalLocation);
                        } else {
                            throw new InvalidDataException("itdPartialRoute.type=" + itdPartialRouteType +
                                            ",itdMeansOfTransport.type=" + itdMeansOfTransportType +
                                            ",itdMeansOfTransport.productName" + itdMeansOfTransportProductName);
                        }

                        XmlPullUtil.skipExit(pp, "itdPartialRoute");
                    }

                    XmlPullUtil.skipExit(pp, "itdPartialRouteList");

                    final List<Fare> fares = new ArrayList<>(2);
                    if (XmlPullUtil.optEnter(pp, "itdFare")) {
                        if (XmlPullUtil.test(pp, "itdSingleTicket")) {
                            final String net = XmlPullUtil.optAttr(pp, "net", null);
                            if (net != null) {
                                final String currencyStr = XmlPullUtil.optAttr(pp, "currency", null);
                                if (currencyStr != null && !currencyStr.isEmpty()) {
                                    final Currency currency = parseCurrency(currencyStr);
                                    final String fareAdult = XmlPullUtil.optAttr(pp, "fareAdult", null);
                                    final String fareChild = XmlPullUtil.optAttr(pp, "fareChild", null);
                                    final String unitName = XmlPullUtil.optAttr(pp, "unitName", null);
                                    final String unitsAdult = XmlPullUtil.optAttr(pp, "unitsAdult", null);
                                    final String unitsChild = XmlPullUtil.optAttr(pp, "unitsChild", null);
                                    final String levelAdult = XmlPullUtil.optAttr(pp, "levelAdult", null);
                                    final String levelChild = XmlPullUtil.optAttr(pp, "levelChild", null);
                                    if (fareAdult != null)
                                        fares.add(new Fare(net.toUpperCase(), Type.ADULT, currency,
                                                Float.parseFloat(fareAdult) * fareCorrectionFactor,
                                                levelAdult != null ? null : unitName,
                                                levelAdult != null ? levelAdult : unitsAdult));
                                    if (fareChild != null)
                                        fares.add(new Fare(net.toUpperCase(), Type.CHILD, currency,
                                                Float.parseFloat(fareChild) * fareCorrectionFactor,
                                                levelChild != null ? null : unitName,
                                                levelChild != null ? levelChild : unitsChild));

                                    if (XmlPullUtil.optEnter(pp, "itdSingleTicket")) {
                                        if (XmlPullUtil.optEnter(pp, "itdGenericTicketList")) {
                                            while (XmlPullUtil.test(pp, "itdGenericTicketGroup")) {
                                                final Fare fare = processItdGenericTicketGroup(pp, net.toUpperCase(),
                                                        currency);
                                                if (fare != null)
                                                    fares.add(fare);
                                            }
                                            XmlPullUtil.skipExit(pp, "itdGenericTicketList");
                                        }
                                        XmlPullUtil.skipExit(pp, "itdSingleTicket");
                                    }
                                }
                            }
                        }
                        XmlPullUtil.skipExit(pp, "itdFare");
                    }

                    XmlPullUtil.skipExit(pp, "itdRoute");

                    final Trip trip = new Trip(
                            now,
                            tripId, null, firstDepartureLocation, lastArrivalLocation, legs,
                            fares.isEmpty() ? null : fares, null, numChanges);

                    if (!cancelled)
                        trips.add(trip);
                }

                XmlPullUtil.skipExit(pp, "itdRouteList");
            }
            XmlPullUtil.skipExit(pp, "itdItinerary");
        }

        setContextTimes(queryTripsContext, later, trips);
        return new QueryTripsResult(header, url.toString(), from, via, to, queryTripsContext, trips);
    }

    private EfaQueryTripsContext buildQueryTripsContext(
            final Location from, final @Nullable Location via, final Location to,
            final boolean dep,
            final TripOptions options) {
        if (statefulTripContextSupported)
            return new StatefulQueryTripsContext();

        return new StatelessQueryTripsContext(from, via, to, dep, options);
    }

    private void setContextTimes(final EfaQueryTripsContext queryTripsContext, final boolean later, final List<Trip> trips) {
        if (statefulTripContextSupported)
            return;

        if (trips == null || trips.isEmpty())
            return;

        final StatelessQueryTripsContext ctx = (StatelessQueryTripsContext) queryTripsContext;
        final Trip firstTrip = trips.get(0);
        final Trip lastTrip = trips.get(trips.size() - 1);
        final Date firstTime = getLastScheduledArrivalTime(firstTrip);
        final Date lastTime = getFirstScheduledDepartureTime(lastTrip);
        Date earliestTime = ctx.earliestTime;
        Date latestTime = ctx.latestTime;
        if (later) {
            if (earliestTime == null)
                earliestTime = firstTime;
            latestTime = lastTime;
        } else {
            earliestTime = firstTime;
            if (latestTime == null)
                latestTime = lastTime;
        }
        ctx.setTimes(earliestTime, latestTime);
    }

    private static boolean PAGING_REF_USE_SCHEDULED = false; // true does not work well

    private static Date getFirstScheduledDepartureTime(final Trip trip) {
        final Leg firstLeg = trip.legs.get(0);
        if (firstLeg instanceof Trip.Public)
            return ((Trip.Public) firstLeg).getDepartureTime(PAGING_REF_USE_SCHEDULED);
        final Trip.Public publicLeg = trip.getFirstPublicLeg();
        final long walkTime = publicLeg.getDepartureTime(false).getTime() - firstLeg.getDepartureTime().getTime();
        return new Date(publicLeg.getDepartureTime(PAGING_REF_USE_SCHEDULED).getTime() - walkTime);
    }

    private static Date getLastScheduledArrivalTime(final Trip trip) {
        final Leg lastLeg = trip.legs.get(trip.legs.size() - 1);
        if (lastLeg instanceof Trip.Public)
            return ((Trip.Public) lastLeg).getArrivalTime(PAGING_REF_USE_SCHEDULED);
        final Trip.Public publicLeg = trip.getLastPublicLeg();
        final long walkTime = lastLeg.getArrivalTime().getTime() - publicLeg.getArrivalTime(false).getTime();
        return new Date(publicLeg.getArrivalTime(PAGING_REF_USE_SCHEDULED).getTime() + walkTime);
    }

    private void processIndividualLeg(
            final XmlPullParser pp, final List<Leg> legs,
            final Trip.Individual.Type individualType, final int distance, final PTDate departureTime,
            final Location departureLocation, final PTDate arrivalTime, final Location arrivalLocation
    ) throws XmlPullParserException, IOException {
        XmlPullUtil.enter(pp, "itdMeansOfTransport");
        XmlPullUtil.skipExit(pp, "itdMeansOfTransport");

        XmlPullUtil.optSkip(pp, "itdStopSeq");
        XmlPullUtil.optSkip(pp, "itdFootPathInfo");

        List<Point> path = null;
        if (XmlPullUtil.test(pp, "itdPathCoordinates"))
            path = processItdPathCoordinates(pp);

        final Trip.Individual leg;
        final Trip.Leg lastLeg = legs.size() > 0 ? legs.get(legs.size() - 1) : null;
        if (lastLeg != null && lastLeg instanceof Trip.Individual
                && ((Trip.Individual) lastLeg).type == individualType) {
            final Trip.Individual lastIndividual = (Trip.Individual) legs.remove(legs.size() - 1);
            if (path != null && lastIndividual.getPath() != null)
                path.addAll(0, lastIndividual.getPath());
            leg = new Trip.Individual(
                    individualType,
                    lastIndividual.departure, lastIndividual.departureTime,
                    arrivalLocation, arrivalTime,
                    distance + lastIndividual.distance);
        } else {
            leg = new Trip.Individual(
                    individualType,
                    departureLocation, departureTime,
                    arrivalLocation, arrivalTime,
                    distance);
        }
        leg.setPath(path);
        legs.add(leg);
    }

    private List<Stop> processItdPoints(
            final Date now,
            final XmlPullParser pp, final Calendar calendar,
            final Integer defDepartureDelay, final Integer defArrivalDelay
    ) throws XmlPullParserException, IOException {
        final List<Stop> intermediateStops = new LinkedList<>();
        while (XmlPullUtil.test(pp, "itdPoint")) {
            Integer departureDelay = XmlPullUtil.optIntAttr(pp, "depDelay", -8888);
            Integer arrivalDelay = XmlPullUtil.optIntAttr(pp, "arrDelay", -8888);
            if (departureDelay == -8888) departureDelay = defDepartureDelay;
            if (arrivalDelay == -8888) arrivalDelay = defArrivalDelay;

            final Location stopLocation = processItdPointAttributes(pp);

            final Position stopPosition = parsePosition(XmlPullUtil.optAttr(pp, "platformName", null));

            XmlPullUtil.enter(pp, "itdPoint");
            XmlPullUtil.optSkip(pp, "genAttrList");
            XmlPullUtil.optSkip(pp, "sPAs");
            XmlPullUtil.require(pp, "itdDateTime");

            PTDate plannedStopArrivalTime = null;
            PTDate predictedStopArrivalTime = null;
            if (processItdDateTime(pp, calendar)) {
                plannedStopArrivalTime = PTDate.fromCalendar(calendar);
                if (arrivalDelay != null) {
                    predictedStopArrivalTime = new PTDate(
                            plannedStopArrivalTime.getTime() + 60000L * arrivalDelay,
                            plannedStopArrivalTime.getOffset());
                }
            }

            PTDate plannedStopDepartureTime = null;
            PTDate predictedStopDepartureTime = null;
            if (!XmlPullUtil.test(pp, "itdDateTime")) {
                // there is only one <itdDateTime>, hence departure is same as arrival
                if (plannedStopArrivalTime != null) {
                    plannedStopDepartureTime = plannedStopArrivalTime;
                    if (departureDelay != null) {
                        predictedStopDepartureTime = new PTDate(
                                plannedStopDepartureTime.getTime() + 60000L * departureDelay,
                                plannedStopDepartureTime.getOffset());
                    }
                }
            } else if (processItdDateTime(pp, calendar)) {
                plannedStopDepartureTime = PTDate.fromCalendar(calendar);
                if (departureDelay != null) {
                    predictedStopDepartureTime = new PTDate(
                            plannedStopDepartureTime.getTime() + 60000L * departureDelay,
                            plannedStopDepartureTime.getOffset());
                }
            }

            if (intermediateStops.isEmpty()) {
                // first stop is departure only, remove arrival
                // note that on the last stop they provide an explicit dummy departure time, so it does not have to be removed here
                plannedStopArrivalTime = null;
                predictedStopArrivalTime = null;
            }

            if (plannedStopArrivalTime != null || plannedStopDepartureTime != null) {
                // only add if there is at least one time, else skip passing station
                final Stop stop = createStop(now, stopLocation,
                        plannedStopArrivalTime, predictedStopArrivalTime, stopPosition, null, arrivalDelay == -9999,
                        plannedStopDepartureTime, predictedStopDepartureTime, stopPosition, null, departureDelay == -9999);
                intermediateStops.add(stop);
            }

            XmlPullUtil.skipExit(pp, "itdPoint");
        }

        return intermediateStops;
    }

    private boolean processPublicLeg(
            final Date now,
            final XmlPullParser pp, final List<Leg> legs, final Calendar calendar,
            final PTDate departureTime, final PTDate departureTargetTime, final Location departureLocation,
            final Position departurePosition, final PTDate arrivalTime, final PTDate arrivalTargetTime,
            final Location arrivalLocation, final Position arrivalPosition
    ) throws XmlPullParserException, IOException {
        final String transportationLineId = XmlPullUtil.optAttr(pp, "stateless", null);
        final String transportationTripCode = XmlPullUtil.optAttr(pp, "tC", null);
        final EfaJourneyRef journeyRef = new EfaJourneyRef(
                transportationLineId, departureLocation.id, transportationTripCode, departureTargetTime);

        final String destinationName = normalizeLocationName(XmlPullUtil.optAttr(pp, "destination", null));
        final String destinationId = XmlPullUtil.optAttr(pp, "destID", null);
        final Destination destination;
        if (destinationName == null) {
            destination = null;
        } else if (destinationId == null) {
            destination = new Destination(
                    destinationName,
                    new Location(LocationType.DIRECTION, null, null, destinationName),
                    !isPublicLegDestinationCommonlyDirection());
        } else {
            destination = new Destination(
                    destinationName,
                    new Location(LocationType.STATION, destinationId, null, destinationName),
                    isPublicLegDestinationCommonlyDirection());
        }

        final String motSymbol = XmlPullUtil.optAttr(pp, "symbol", null);
        final String motType = XmlPullUtil.optAttr(pp, "motType", null);
        final String motShortName = XmlPullUtil.optAttr(pp, "shortname", null);
        final String motName = XmlPullUtil.attr(pp, "name");
        final String motTrainName = XmlPullUtil.optAttr(pp, "trainName", null);
        final String motTrainType = XmlPullUtil.optAttr(pp, "trainType", null);

        XmlPullUtil.enter(pp, "itdMeansOfTransport");

        XmlPullUtil.require(pp, "motDivaParams");
        final String divaNetwork = XmlPullUtil.attr(pp, "network");
        final String divaLine = XmlPullUtil.attr(pp, "line");
        final String divaSupplement = XmlPullUtil.optAttr(pp, "supplement", "");
        final String divaDirection = XmlPullUtil.attr(pp, "direction");
        final String divaProject = XmlPullUtil.optAttr(pp, "project", "");
        final String lineId = divaNetwork + ':' + divaLine + ':' + divaSupplement + ':' + divaDirection + ':'
                + divaProject;
        XmlPullUtil.skipExit(pp, "itdMeansOfTransport");

        final Line line;
        if ("AST".equals(motSymbol))
            line = newLine(null, divaNetwork, Product.BUS, "AST");
        else
            line = parseLine(lineId, divaNetwork, motType, motSymbol, motShortName, motName, motTrainType, motShortName,
                    motTrainName);

        final Integer departureDelay;
        final Integer arrivalDelay;
        final boolean cancelled;
        if (XmlPullUtil.test(pp, "itdRBLControlled")) {
            departureDelay = XmlPullUtil.optIntAttr(pp, "delayMinutes", 0);
            arrivalDelay = XmlPullUtil.optIntAttr(pp, "delayMinutesArr", 0);
            cancelled = departureDelay == -9999 || arrivalDelay == -9999;

            XmlPullUtil.next(pp);
        } else {
            departureDelay = null;
            arrivalDelay = null;
            cancelled = false;
        }

        boolean lowFloorVehicle = false;
        String message = null;
        if (XmlPullUtil.optEnter(pp, "itdInfoTextList")) {
            while (XmlPullUtil.test(pp, "infoTextListElem")) {
                final String text = XmlPullUtil.valueTag(pp, "infoTextListElem");
                if (text != null) {
                    final String lcText = text.toLowerCase();
                    if (lcText.startsWith("niederflurwagen")) // KVV
                        lowFloorVehicle = true;
                    else if (lcText.contains("ruf") || lcText.contains("anmeld")) // Bedarfsverkehr
                        message = text;
                }
            }
            XmlPullUtil.skipExit(pp, "itdInfoTextList");
        }

        XmlPullUtil.optSkip(pp, "itdFootPathInfo");

        while (XmlPullUtil.optEnter(pp, "infoLink")) {
            XmlPullUtil.optSkip(pp, "paramList");
            final String infoLinkText = XmlPullUtil.valueTag(pp, "infoLinkText");
            if (message == null)
                message = infoLinkText;
            XmlPullUtil.skipExit(pp, "infoLink");
        }

        XmlPullUtil.optSkip(pp, "itdFrequencyInfo");

        List<Stop> intermediateStops = null;
        if (XmlPullUtil.optEnter(pp, "itdStopSeq")) {
            intermediateStops = processItdPoints(now, pp, calendar, departureDelay, arrivalDelay);
            XmlPullUtil.skipExit(pp, "itdStopSeq");

            // remove first and last, because they are not intermediate
            final int size = intermediateStops.size();
            if (size >= 2) {
                final Location lastLocation = intermediateStops.get(size - 1).location;
                if (!lastLocation.equals(arrivalLocation))
                    throw new InvalidDataException(lastLocation + " vs " + arrivalLocation);
                intermediateStops.remove(size - 1);

                final Location firstLocation = intermediateStops.get(0).location;
                if (!firstLocation.equals(departureLocation))
                    throw new InvalidDataException(firstLocation + " vs " + departureLocation);
                intermediateStops.remove(0);
            }
        } else {
            log.warn("itdStopSeq not found");
        }

        List<Point> path = null;
        if (XmlPullUtil.test(pp, "itdPathCoordinates"))
            path = processItdPathCoordinates(pp);

        XmlPullUtil.optSkip(pp, "itdITPathDescription");
        XmlPullUtil.optSkip(pp, "itdInterchangePathCoordinates");

        boolean wheelChairAccess = false;
        if (XmlPullUtil.optEnter(pp, "genAttrList")) {
            while (XmlPullUtil.optEnter(pp, "genAttrElem")) {
                final String name = XmlPullUtil.valueTag(pp, "name");
                final String value = XmlPullUtil.valueTag(pp, "value");
                XmlPullUtil.skipExit(pp, "genAttrElem");

                // System.out.println("genAttrElem: name='" + name + "' value='" + value + "'");

                if ("PlanWheelChairAccess".equals(name) && "1".equals(value))
                    wheelChairAccess = true;
            }
            XmlPullUtil.skipExit(pp, "genAttrList");
        }

        if (XmlPullUtil.optEnter(pp, "nextDeps")) {
            while (XmlPullUtil.test(pp, "itdDateTime")) {
                processItdDateTime(pp, calendar);
                /* final Date nextDepartureTime = */calendar.getTime();
            }
            XmlPullUtil.skipExit(pp, "nextDeps");
        }

        final Set<Line.Attr> lineAttrs = new HashSet<>();
        if (wheelChairAccess || lowFloorVehicle)
            lineAttrs.add(Line.Attr.WHEEL_CHAIR_ACCESS);
        final Line styledLine = new Line(
                network, line.id, line.operator, line.product, line.label, null,
                lineStyle(line.operator, line.product, line.label, null), lineAttrs, null);

        final Stop departure = createStop(now, departureLocation, true,
                departureTargetTime != null ? departureTargetTime : departureTime,
                departureTime != null ? departureTime : null, departurePosition, null, false);
        final Stop arrival = createStop(now, arrivalLocation, false,
                arrivalTargetTime != null ? arrivalTargetTime : arrivalTime, arrivalTime != null ? arrivalTime : null,
                arrivalPosition, null, false);

        final Trip.Public leg = new Trip.Public(styledLine, destination, departure, arrival, intermediateStops, message, journeyRef);
        if (path != null && path.size() > (intermediateStops == null ? 0 : intermediateStops.size()) + 2)
            leg.setPath(path);
        legs.add(leg);

        return cancelled;
    }

    private QueryTripsResult doQueryTripsMobile(
            final HttpUrl url, final Location from, final @Nullable Location via,
            final Location to, final Reader reader,
            final boolean loadPath,
            final boolean later,
            final EfaQueryTripsContext queryTripsContext
    ) throws XmlPullParserException, IOException {
// final java.io.BufferedReader bufferedReader = new java.io.BufferedReader(reader);
// bufferedReader.mark(10000000);
// String sx;
// StringBuilder b = new StringBuilder();
// while ((sx = bufferedReader.readLine()) != null) b.append(sx);
// sx = b.toString();
// bufferedReader.reset();
        final XmlPullParser pp = parserFactory.newPullParser();
// pp.setInput(bufferedReader);
        pp.setInput(reader);

        final Date now = new Date();
        final SessionContext sessionContext = new SessionContext();
        final ResultHeader header = enterEfa(pp, sessionContext);
        XmlPullUtil.optSkip(pp, "msgs");

        final Calendar plannedTimeCal = new GregorianCalendar(timeZone);
        final Calendar predictedTimeCal = new GregorianCalendar(timeZone);

        final List<Trip> trips = new ArrayList<>();

        if (XmlPullUtil.optEnter(pp, "ts")) {
            while (XmlPullUtil.optEnter(pp, "tp")) {
                XmlPullUtil.optSkip(pp, "attrs");

                XmlPullUtil.valueTag(pp, "d"); // duration
                final int numChanges = Integer.parseInt(XmlPullUtil.valueTag(pp, "ic"));
                XmlPullUtil.valueTag(pp, "de");
                XmlPullUtil.optValueTag(pp, "optval", null);
                XmlPullUtil.optValueTag(pp, "alt", null);
                final String tripId = XmlPullUtil.optValueTag(pp, "gix", null);

                XmlPullUtil.enter(pp, "ls");

                final List<Trip.Leg> legs = new LinkedList<>();
                Location firstDepartureLocation = null;
                Location lastArrivalLocation = null;

                while (XmlPullUtil.test(pp, "l")) {
                    XmlPullUtil.enter(pp, "l");
                    XmlPullUtil.optSkip(pp, "rtStatus");

                    XmlPullUtil.enter(pp, "ps");

                    Stop departure = null;
                    Stop arrival = null;

                    while (XmlPullUtil.optEnter(pp, "p")) {
                        final String name = XmlPullUtil.valueTag(pp, "n");
                        final String usage = XmlPullUtil.valueTag(pp, "u");
                        XmlPullUtil.optValueTag(pp, "de", null);
                        XmlPullUtil.optValueTag(pp, "gid", null);
                        XmlPullUtil.optValueTag(pp, "pgid", null);
                        XmlPullUtil.optValueTag(pp, "rtStatus", null);
                        XmlPullUtil.requireSkip(pp, "dt");

                        parseMobileSt(pp, plannedTimeCal, predictedTimeCal);

                        XmlPullUtil.optSkip(pp, "lis"); // links

                        XmlPullUtil.enter(pp, "r");
                        final String id = XmlPullUtil.valueTag(pp, "id");
                        XmlPullUtil.optValueTag(pp, "a", null);
                        final Position position = parsePosition(XmlPullUtil.optValueTag(pp, "pl", null));
                        final String place = normalizeLocationName(XmlPullUtil.optValueTag(pp, "pc", null));
                        final Point coord = parseCoord(XmlPullUtil.optValueTag(pp, "c", null));
                        XmlPullUtil.skipExit(pp, "r");

                        final Location location;
                        if (id.equals("99999997") || id.equals("99999998"))
                            location = new Location(LocationType.ADDRESS, null, coord, place, name);
                        else
                            location = new Location(LocationType.STATION, id, coord, place, name);

                        XmlPullUtil.skipExit(pp, "p");

                        final PTDate plannedTime = plannedTimeCal.isSet(Calendar.HOUR_OF_DAY)
                                ? PTDate.fromCalendar(plannedTimeCal) : null;
                        final PTDate predictedTime = predictedTimeCal.isSet(Calendar.HOUR_OF_DAY)
                                ? PTDate.fromCalendar(predictedTimeCal) : null;

                        if ("departure".equals(usage)) {
                            departure = createStop(now, location, true, plannedTime, predictedTime, position, null, false);
                            if (firstDepartureLocation == null)
                                firstDepartureLocation = location;
                        } else if ("arrival".equals(usage)) {
                            arrival = createStop(now, location, false, plannedTime, predictedTime, position, null, false);
                            lastArrivalLocation = location;
                        } else {
                            throw new InvalidDataException("unknown usage: " + usage);
                        }
                    }

                    checkState(departure != null);
                    checkState(arrival != null);

                    XmlPullUtil.skipExit(pp, "ps");

                    final boolean isRealtime = XmlPullUtil.valueTag(pp, "realtime").equals("1");

                    final LineDestinationAndCancelled parseMobileMResult = parseMobileM(pp, false);

                    final List<Point> path;
                    if (XmlPullUtil.test(pp, "pt"))
                        path = processCoordinateStrings(pp, "pt");
                    else
                        path = null;

                    final List<Stop> intermediateStops;
                    XmlPullUtil.require(pp, "pss");
                    if (XmlPullUtil.optEnter(pp, "pss")) {
                        intermediateStops = new LinkedList<>();

                        while (XmlPullUtil.test(pp, "s")) {
                            plannedTimeCal.clear();
                            predictedTimeCal.clear();

                            final String s = XmlPullUtil.valueTag(pp, "s");
                            final String[] intermediateParts = s.split(";");
                            final String id = intermediateParts[0];
                            if (!id.equals(departure.location.id) && !id.equals(arrival.location.id)) {
                                final String name = normalizeLocationName(intermediateParts[1]);

                                if (!(intermediateParts[2].startsWith("000") && intermediateParts[3].startsWith("000"))) {
                                    ParserUtils.parseIsoDate(plannedTimeCal, intermediateParts[2]);
                                    ParserUtils.parseIsoTime(plannedTimeCal, intermediateParts[3]);

                                    if (isRealtime) {
                                        ParserUtils.parseIsoDate(predictedTimeCal, intermediateParts[2]);
                                        ParserUtils.parseIsoTime(predictedTimeCal, intermediateParts[3]);

                                        if (intermediateParts.length > 5 && intermediateParts[5].length() > 0) {
                                            final int delay = Integer.parseInt(intermediateParts[5]);
                                            predictedTimeCal.add(Calendar.MINUTE, delay);
                                        }
                                    }
                                }
                                final String coordPart = intermediateParts[4];

                                final Point coords;
                                if (!"::".equals(coordPart)) {
                                    final String[] coordParts = coordPart.split(":");
                                    final String mapName = coordParts[2];
                                    if (COORD_FORMAT.equals(mapName)) {
                                        if (coordParts.length < 2)
                                            throw new ParserException("cannot parse coordinate: " + coordPart);
                                        final double lat = Double.parseDouble(coordParts[1]);
                                        final double lon = Double.parseDouble(coordParts[0]);
                                        coords = Point.fromDouble(lat, lon);
                                    } else {
                                        coords = null;
                                    }
                                } else {
                                    coords = null;
                                }
                                final Location location = new Location(LocationType.STATION, id, coords, null, name);

                                final PTDate plannedTime = plannedTimeCal.isSet(Calendar.HOUR_OF_DAY)
                                        ? PTDate.fromCalendar(plannedTimeCal) : null;
                                final PTDate predictedTime = predictedTimeCal.isSet(Calendar.HOUR_OF_DAY)
                                        ? PTDate.fromCalendar(predictedTimeCal) : null;
                                if (plannedTime != null || predictedTime != null) {
                                    // only add if there is at least one time, else skip passing station
                                    final Stop stop = createStop(now, location, false, plannedTime, predictedTime, null, null, false);
                                    intermediateStops.add(stop);
                                }
                            }
                        }

                        XmlPullUtil.skipExit(pp, "pss");
                    } else {
                        intermediateStops = null;
                    }

                    XmlPullUtil.optSkip(pp, "interchange");

                    final StringBuilder message = new StringBuilder();
                    if (XmlPullUtil.optEnter(pp, "ns")) {
                        while (XmlPullUtil.optEnter(pp, "no")) {
                            final String heading = XmlPullUtil.optValueTag(pp, "he", null);
                            if (heading != null) {
                                if (messagesAsSimpleHtml)
                                    message.append("<b><u>").append(heading).append("</u></b><br>");
                                else
                                    message.append(heading).append("\n");
                            }
                            final String text = XmlPullUtil.optValueTag(pp, "tx", null);
                            if (text != null)
                                message.append(text).append(messagesAsSimpleHtml ? "<br>" : "\n");
                            XmlPullUtil.skipExit(pp, "no");
                        }
                        XmlPullUtil.skipExit(pp, "ns");
                    }

                    XmlPullUtil.skipExit(pp, "l");

                    if (parseMobileMResult.line == Line.FOOTWAY) {
                        final Trip.Individual leg = new Trip.Individual(Trip.Individual.Type.WALK, departure.location,
                                departure.getDepartureTime(), arrival.location, arrival.getArrivalTime(), 0);
                        leg.setPath(path);
                        legs.add(leg);
                    } else if (parseMobileMResult.line == Line.TRANSFER) {
                        final Trip.Individual leg = new Trip.Individual(Trip.Individual.Type.TRANSFER, departure.location,
                                departure.getDepartureTime(), arrival.location, arrival.getArrivalTime(), 0);
                        leg.setPath(path);
                        legs.add(leg);
                    } else if (parseMobileMResult.line == Line.SECURE_CONNECTION
                            || parseMobileMResult.line == Line.DO_NOT_CHANGE) {
                        // ignore
                    } else {
                        final Trip.Public leg = new Trip.Public(parseMobileMResult.line, parseMobileMResult.destination, departure, arrival,
                                intermediateStops, message.length() > 0 ? message.toString() : null,
                                new EfaJourneyRef(parseMobileMResult.transportationId, departure.location.id,
                                        parseMobileMResult.tripCode, departure.plannedDepartureTime));
                        if (path != null && path.size() > (intermediateStops == null ? 0 : intermediateStops.size()) + 2)
                            leg.setPath(path);
                        legs.add(leg);
                    }
                }

                XmlPullUtil.skipExit(pp, "ls");

                XmlPullUtil.optSkip(pp, "seqroutes");

                final List<Fare> fares;
                if (XmlPullUtil.optEnter(pp, "tcs")) {
                    fares = new ArrayList<>(2);
                    XmlPullUtil.optSkipMultiple(pp, "tc"); // TODO fares
                    XmlPullUtil.skipExit(pp, "tcs");
                } else {
                    fares = null;
                }

                final Trip trip = new Trip(
                        now,
                        tripId, null, firstDepartureLocation, lastArrivalLocation, legs, fares, null,
                        numChanges);
                trips.add(trip);

                XmlPullUtil.skipExit(pp, "tp");
            }

            XmlPullUtil.skipExit(pp, "ts");
        }

        if (trips.isEmpty())
            return new QueryTripsResult(header, QueryTripsResult.Status.NO_TRIPS);

        setContextTimes(queryTripsContext, later, trips);
        return new QueryTripsResult(header, url.toString(), from, via, to, queryTripsContext, trips);
    }

    private List<Point> processItdPathCoordinates(final XmlPullParser pp) throws XmlPullParserException, IOException {
        XmlPullUtil.enter(pp, "itdPathCoordinates");
        final List<Point> path;

        final String ellipsoid = XmlPullUtil.valueTag(pp, "coordEllipsoid");
        if ("WGS84".equals(ellipsoid)) {
            final String type = XmlPullUtil.valueTag(pp, "coordType");
            if (!"GEO_DECIMAL".equals(type))
                throw new InvalidDataException("unknown type: " + type);
            if (XmlPullUtil.test(pp, "itdCoordinateString")) {
                path = processCoordinateStrings(pp, "itdCoordinateString");
            } else if (XmlPullUtil.test(pp, "itdCoordinateBaseElemList")) {
                path = processCoordinateBaseElems(pp);
            } else {
                throw new InvalidDataException(pp.getPositionDescription());
            }
        } else {
            path = null;
        }

        XmlPullUtil.skipExit(pp, "itdPathCoordinates");
        return path;
    }

    private @Nullable List<Point> processCoordinateStrings(final XmlPullParser pp, final String tag)
            throws XmlPullParserException, IOException {
        final List<Point> path = new LinkedList<>();

        final String value = XmlPullUtil.optValueTag(pp, tag, null);
        if (value != null) {
            for (final String coordStr : value.split(" +"))
                path.add(parseCoord(coordStr));
            return path;
        } else {
            return null;
        }
    }

    private List<Point> processCoordinateBaseElems(final XmlPullParser pp) throws XmlPullParserException, IOException {
        final List<Point> path = new LinkedList<>();

        XmlPullUtil.enter(pp, "itdCoordinateBaseElemList");

        while (XmlPullUtil.optEnter(pp, "itdCoordinateBaseElem")) {
            final double x = Double.parseDouble(XmlPullUtil.valueTag(pp, "x"));
            final double y = Double.parseDouble(XmlPullUtil.valueTag(pp, "y"));
            path.add(Point.fromDouble(y, x));

            XmlPullUtil.skipExit(pp, "itdCoordinateBaseElem");
        }

        XmlPullUtil.skipExit(pp, "itdCoordinateBaseElemList");

        return path;
    }

    private Point parseCoord(final String coordStr) throws ParserException {
        if (coordStr == null)
            return null;

        final String[] parts = coordStr.split(",");
        if (parts.length < 2)
            throw new ParserException("cannot parse coordinate: " + coordStr);
        final double lat = Double.parseDouble(parts[1]);
        final double lon = Double.parseDouble(parts[0]);
        return Point.fromDouble(lat, lon);
    }

    private Point processCoordAttr(final XmlPullParser pp) {
        final String mapName = XmlPullUtil.optAttr(pp, "mapName", null);
        final double x = XmlPullUtil.optFloatAttr(pp, "x", 0);
        final double y = XmlPullUtil.optFloatAttr(pp, "y", 0);

        if (mapName == null || (x == 0 && y == 0))
            return null;

        if (!COORD_FORMAT.equals(mapName))
            return null;

        return Point.fromDouble(y, x);
    }

    private Product majorMeansToProduct(final int majorMeans) {
        switch (majorMeans) {
            case 1:
                return Product.SUBWAY;
            case 2:
                return Product.SUBURBAN_TRAIN;
            case 3:
                return Product.BUS;
            case 4:
                return Product.TRAM;
            default:
                log.info("unknown STOP_MAJOR_MEANS value: {}", majorMeans);
                return null;
        }
    }

    private Fare processItdGenericTicketGroup(final XmlPullParser pp, final String net, final Currency currency)
            throws XmlPullParserException, IOException {
        XmlPullUtil.enter(pp, "itdGenericTicketGroup");

        Type type = null;
        float fare = 0;

        while (XmlPullUtil.optEnter(pp, "itdGenericTicket")) {
            final String key = XmlPullUtil.valueTag(pp, "ticket");
            final String value = XmlPullUtil.valueTag(pp, "value");

            if (key.equals("FOR_RIDER")) {
                final String typeStr = value.split(" ")[0].toUpperCase();
                if (typeStr.equals("REGULAR"))
                    type = Type.ADULT;
                else
                    type = Type.valueOf(typeStr);
            } else if (key.equals("PRICE")) {
                fare = Float.parseFloat(value) * fareCorrectionFactor;
            }

            XmlPullUtil.skipExit(pp, "itdGenericTicket");
        }

        XmlPullUtil.skipExit(pp, "itdGenericTicketGroup");

        if (type != null)
            return new Fare(net, type, currency, fare, null, null);
        else
            return null;
    }

    private Currency parseCurrency(final String currencyStr) {
        if (currencyStr.equals("US$"))
            return Currency.getInstance("USD");
        if (currencyStr.equals("Dirham"))
            return Currency.getInstance("AED");
        return ParserUtils.getCurrency(currencyStr);
    }

    private static final Pattern P_POSITION = Pattern.compile(
            "(?:Gleis|Gl\\.|Bahnsteig|Bstg\\.|Bussteig|Busstg\\.|Steig|Hp\\.|Stop|Pos\\.|Zone|Platform|Stand|Bay|Stance)?\\s*(.+)",
            Pattern.CASE_INSENSITIVE);

    @Override
    protected Position parsePosition(final String position) {
        if (position == null)
            return null;

        if (position.startsWith("Ri.") || position.startsWith("Richtung "))
            return null;

        final Matcher m = P_POSITION.matcher(position);
        if (m.matches())
            return super.parsePosition(m.group(1));

        return super.parsePosition(position);
    }

    private void appendLocationParams(
            final HttpUrl.Builder url,
            final Location location,
            final String paramSuffix
    ) throws ParserException {
        if (location.type == LocationType.STATION && location.hasId()) {
            url.addEncodedQueryParameter("type_" + paramSuffix, "stop");
            url.addEncodedQueryParameter("name_" + paramSuffix,
                    ParserUtils.urlEncode(normalizeStationId(location.id), requestUrlEncoding));
        } else if (location.type == LocationType.POI && location.hasId()) {
            url.addEncodedQueryParameter("type_" + paramSuffix, "poi");
            url.addEncodedQueryParameter("name_" + paramSuffix, ParserUtils.urlEncode(location.id, requestUrlEncoding));
        } else if (location.type == LocationType.ADDRESS && location.id != null && location.id.contains(":")) {
            url.addEncodedQueryParameter("type_" + paramSuffix, "address");
            url.addEncodedQueryParameter("name_" + paramSuffix, ParserUtils.urlEncode(location.id, requestUrlEncoding));
        } else if ((location.type == LocationType.ADDRESS || location.type == LocationType.COORD)
                && location.hasCoord()) {
            url.addEncodedQueryParameter("type_" + paramSuffix, "coord");
            url.addEncodedQueryParameter("name_" + paramSuffix,
                    ParserUtils.urlEncode(String.format(Locale.ENGLISH, "%.7f:%.7f:%s", location.getLonAsDouble(),
                            location.getLatAsDouble(), COORD_FORMAT), requestUrlEncoding));
        } else if (location.name != null) {
            url.addEncodedQueryParameter("type_" + paramSuffix, "any");
            url.addEncodedQueryParameter("name_" + paramSuffix,
                    ParserUtils.urlEncode(location.name, requestUrlEncoding));
        } else {
            throw new InvalidDataException("cannot append location: " + location);
        }
    }

    private static final Map<WalkSpeed, String> WALKSPEED_MAP = new HashMap<>();

    static {
        WALKSPEED_MAP.put(WalkSpeed.SLOW, "slow");
        WALKSPEED_MAP.put(WalkSpeed.NORMAL, "normal");
        WALKSPEED_MAP.put(WalkSpeed.FAST, "fast");
    }

    private ResultHeader enterItdRequest(
            final XmlPullParser pp,
            final SessionContext sessionContext
    ) throws XmlPullParserException, IOException {
        if (pp.getEventType() != XmlPullParser.START_DOCUMENT)
            throw new ParserException("start of document expected");

        pp.next();

        if (pp.getEventType() == XmlPullParser.DOCDECL)
            pp.next();

        if (pp.getEventType() == XmlPullParser.END_DOCUMENT)
            throw new ParserException("empty document");

        XmlPullUtil.require(pp, "itdRequest");

        final String serverVersion = XmlPullUtil.optAttr(pp, "version", null);
        final String now = XmlPullUtil.optAttr(pp, "now", null);
        final String sessionId = XmlPullUtil.optAttr(pp, "sessionID", null);
        final String serverId = XmlPullUtil.optAttr(pp, "serverID", null);

        final long serverTime;
        if (now != null) {
            final Calendar calendar = new GregorianCalendar(timeZone);
            ParserUtils.parseIsoDate(calendar, now.substring(0, 10));
            ParserUtils.parseEuropeanTime(calendar, now.substring(11));
            serverTime = calendar.getTimeInMillis();
        } else {
            serverTime = 0;
        }

        final ResultHeader header = new ResultHeader(network, SERVER_PRODUCT, serverVersion, serverId, serverTime);

        if (sessionContext != null) {
            sessionContext.sessionId = sessionId;
        }

        XmlPullUtil.enter(pp, "itdRequest");

        XmlPullUtil.optSkip(pp, "itdMessageList");
        XmlPullUtil.optSkip(pp, "clientHeaderLines");
        XmlPullUtil.optSkip(pp, "itdVersionInfo");
        XmlPullUtil.optSkip(pp, "itdLayoutParams");
        XmlPullUtil.optSkip(pp, "itdInfoLinkList");
        XmlPullUtil.optSkip(pp, "serverMetaInfo");

        return header;
    }

    private ResultHeader enterEfa(
            final XmlPullParser pp,
            final SessionContext sessionContext
    ) throws XmlPullParserException, IOException {
        if (pp.getEventType() != XmlPullParser.START_DOCUMENT)
            throw new ParserException("start of document expected");

        pp.next();

        if (pp.getEventType() == XmlPullParser.END_DOCUMENT)
            throw new ParserException("empty document");

        XmlPullUtil.enter(pp, "efa");

        if (XmlPullUtil.test(pp, "error")) {
            final String message = XmlPullUtil.valueTag(pp, "error");
            throw new ParserException(message);
        } else {
            final String now = XmlPullUtil.valueTag(pp, "now");
            final Calendar serverTime = new GregorianCalendar(timeZone);
            ParserUtils.parseIsoDate(serverTime, now.substring(0, 10));
            ParserUtils.parseEuropeanTime(serverTime, now.substring(11));

            final Map<String, String> params = processPas(pp);
            final String requestId = params.get("requestID");
            final String sessionId = params.get("sessionID");
            final String serverId = params.get("serverID");

            final ResultHeader header = new ResultHeader(
                    network, SERVER_PRODUCT, null, serverId, serverTime.getTimeInMillis());

            if (sessionContext != null) {
                sessionContext.sessionId = sessionId;
                sessionContext.requestId = requestId;
            }

            return header;
        }
    }

    private Map<String, String> processPas(final XmlPullParser pp) throws XmlPullParserException, IOException {
        final Map<String, String> params = new HashMap<>();

        XmlPullUtil.enter(pp, "pas");

        while (XmlPullUtil.optEnter(pp, "pa")) {
            final String name = XmlPullUtil.valueTag(pp, "n");
            final String value = XmlPullUtil.optValueTag(pp, "v", "");
            params.put(name, value);
            XmlPullUtil.skipExit(pp, "pa");
        }

        XmlPullUtil.skipExit(pp, "pas");

        return params;
    }
}
