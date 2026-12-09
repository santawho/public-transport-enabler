/*
 * Copyright 2010-2015 the original author or authors.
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

import de.schildbach.pte.NetworkId;
import de.schildbach.pte.dto.JourneyRef;
import de.schildbach.pte.dto.Location;
import de.schildbach.pte.dto.LocationType;
import de.schildbach.pte.dto.NearbyLocationsResult;
import de.schildbach.pte.dto.Product;
import de.schildbach.pte.dto.QueryDeparturesResult;
import de.schildbach.pte.dto.QueryJourneyResult;
import de.schildbach.pte.dto.QueryTripsContext;
import de.schildbach.pte.dto.QueryTripsResult;
import de.schildbach.pte.dto.SuggestLocationsResult;
import de.schildbach.pte.dto.TripOptions;
import okhttp3.HttpUrl;

import javax.annotation.Nullable;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Date;
import java.util.Set;

import static java.util.Objects.requireNonNull;

/**
 * @author Andreas Schildbach
 */
public class VvmProvider extends AbstractEfaProvider {
    private static final HttpUrl API_BASE = HttpUrl.parse("https://mobile.defas-fgi.de/vvmapp/");

    private static final String DEPARTURE_MONITOR_ENDPOINT = "XML_DM_REQUEST";
    private static final String TRIP_ENDPOINT = "XML_TRIP_REQUEST2";

    public VvmProvider() {
        super(NetworkId.VVM, true, API_BASE, DEPARTURE_MONITOR_ENDPOINT, TRIP_ENDPOINT, null, null, null, null);
        setRequestUrlEncoding(StandardCharsets.UTF_8);
        setNeedsSpEncId(true);
        httpClient.setContentEncodingFromXmlPragma(true);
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
            return mobileCoordRequest(types, location.coord, maxDistance, maxLocations);

        if (location.type != LocationType.STATION)
            throw new IllegalArgumentException("cannot handle: " + location.type);

        throw new IllegalArgumentException("station"); // TODO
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

        return queryDeparturesMobile(station.id, time, maxEvents, equivsMode);
    }

    @Override
    public SuggestLocationsResult suggestLocations(final CharSequence constraint,
                                                   final @Nullable Set<LocationType> types, final int maxLocations) throws IOException {
        return mobileStopfinderRequest(constraint, types, maxLocations);
    }

    @Override
    public QueryJourneyResult queryJourney(
            final JourneyRef aJourneyRef,
            final boolean splitSubJourneys,
            final boolean loadPath) throws IOException {
        return queryJourneyMobile((EfaJourneyRef) aJourneyRef, loadPath);
    }

    @Override
    public QueryTripsResult queryTrips(
            final Location from, final @Nullable Location via, final Location to,
            final Date date, final boolean dep,
            final @Nullable TripOptions options,
            final boolean loadPath) throws IOException {
        return queryTripsMobile(from, via, to, date, dep, options, loadPath);
    }

    @Override
    public QueryTripsResult queryMoreTrips(
            final QueryTripsContext contextObj, final boolean later,
            final boolean loadPath) throws IOException {
        return queryMoreTripsMobile(contextObj, later, loadPath);
    }
}
