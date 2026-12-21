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

package de.schildbach.pte.provider.hafas;

import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;

import javax.annotation.Nullable;

import de.schildbach.pte.NetworkId;
import de.schildbach.pte.Standard;
import de.schildbach.pte.dto.Line;
import de.schildbach.pte.dto.Product;

import de.schildbach.pte.dto.Style;
import okhttp3.HttpUrl;

/**
 * Provider implementation for Saarfahrplan (Saarland, Germany).
 * 
 * @author Andreas Schildbach
 */
public class SaarVVProvider extends AbstractHafasClientInterfaceProvider {
    private static final HttpUrl API_BASE = HttpUrl.parse("https://saarfahrplan.de/bin/");
    private static final Product[] PRODUCTS_MAP = {
            Product.HIGH_SPEED_TRAIN, // ICE, TGV
            Product.HIGH_SPEED_TRAIN, // IC
            Product.COACH, // CFL Saarbrückenexpress L40 requires search option InterRegio (used to be HIGH_SPEED_TRAIN)
            Product.REGIONAL_TRAIN,

            Product.SUBURBAN_TRAIN,
            Product.SUBWAY, // not requestable on web app, not defined in translations
            Product.TRAM, // Saarbahn
            Product.BUS,

            Product.FERRY, // added with each other selection. Used to be CABLECAR, why, where?
            Product.ON_DEMAND,
            Product.BUS, // Schulbus, is this a BUS, a COACH, or something different?
    };
    private static final String DEFAULT_API_CLIENT = "{\"id\":\"ZPS-SAAR\",\"type\":\"WEB\",\"name\":\"webapp\",\"l\":\"vs_webapp\"}";
    private static final String WEBAPP_CONFIG_URL = "https://saarfahrplan.de/config/webapp.config.json";

    public SaarVVProvider() {
        this(DEFAULT_API_CLIENT, WEBAPP_CONFIG_URL);
    }

    public SaarVVProvider(final String apiAuthorization) {
        this(DEFAULT_API_CLIENT, apiAuthorization);
    }

    public SaarVVProvider(final String apiClient, final String apiAuthorization) {
        super(NetworkId.SAARVV, API_BASE, PRODUCTS_MAP);
        setApiVersion("1.63");
        setApiClient(apiClient);
        setApiAuthorization(apiAuthorization);
        setStyles(STYLES);
    }

    @Override
    protected boolean supportsStationBoardKeepDistinct() {
        return true;
    }

    private final Set<Product> PRODUCTS_HAVING_DESTINATION_AS_DIRECTION = Set.of(
            Product.HIGH_SPEED_TRAIN,
            Product.REGIONAL_TRAIN,
            Product.SUBURBAN_TRAIN);

    @Override
    protected String[] splitDirectionName(final String name, @Nullable final Line line) {
        if (line != null && PRODUCTS_HAVING_DESTINATION_AS_DIRECTION.contains(line.product))
            return splitStationName(name);
        else
            return noPlaceStationName(name);
    }

    @Override
    protected String[] splitStationName(final String name) {
        final Matcher m = P_SPLIT_NAME_LAST_COMMA.matcher(name);
        if (m.matches())
            return new String[] { m.group(2), m.group(1) };

        return super.splitStationName(name);
    }

    @Override
    protected String[] splitPOI(final String poi) {
        final Matcher m = P_SPLIT_NAME_FIRST_COMMA.matcher(poi);
        if (m.matches())
            return new String[] { m.group(1), m.group(2) };

        return super.splitStationName(poi);
    }

    @Override
    protected String[] splitAddress(final String address) {
        final Matcher m = P_SPLIT_NAME_FIRST_COMMA.matcher(address);
        if (m.matches())
            return new String[] { m.group(1), m.group(2) };

        return super.splitStationName(address);
    }

    private static final Style.Shape SAARVV_SHAPE = Style.Shape.ROUNDED;

    protected static final Map<String, Style> STYLES = new HashMap<>();

    static {
        STYLES.put(Character.toString(Product.HIGH_SPEED_TRAIN.code), new Style(SAARVV_SHAPE, Style.rgb(232, 66, 97), Style.WHITE));
        STYLES.put(Character.toString(Product.REGIONAL_TRAIN.code), new Style(SAARVV_SHAPE, Style.rgb(152, 194, 28), Style.WHITE));
        STYLES.put(Character.toString(Product.SUBURBAN_TRAIN.code), new Style(SAARVV_SHAPE, Style.rgb(67, 152, 68), Style.WHITE));
        STYLES.put(Character.toString(Product.SUBWAY.code), new Style(SAARVV_SHAPE, Style.rgb(0, 101, 174), Style.WHITE));
        STYLES.put(Character.toString(Product.TRAM.code), new Style(SAARVV_SHAPE, Style.rgb(237, 135, 34), Style.WHITE));
        STYLES.put(Character.toString(Product.BUS.code), new Style(Style.rgb(170, 85, 153), Style.WHITE));
        STYLES.put(Character.toString(Product.ON_DEMAND.code), new Style(Style.rgb(255, 203, 20), Style.WHITE));
        STYLES.put(Character.toString(Product.FERRY.code), new Style(SAARVV_SHAPE, Style.rgb(119, 91, 152), Style.WHITE));
        STYLES.put(Character.toString(Product.COACH.code), new Style(SAARVV_SHAPE, Style.rgb(232, 66, 97), Style.WHITE));
        STYLES.put(Character.toString(Product.REPLACEMENT_SERVICE.code), new Style(Standard.COLOR_BACKGROUND_REPLACEMENT_SERVICE, Style.WHITE));

        STYLES.put(null, new Style(Style.DKGRAY, Style.WHITE));

        STYLES.put("DB Regio AG Mitte|SS10", new Style(SAARVV_SHAPE, Style.rgb(238, 29, 35), Style.WHITE));
        STYLES.put("DB Regio AG Mitte|SS11", new Style(SAARVV_SHAPE, Style.rgb(245, 130, 32), Style.WHITE));
        STYLES.put("DB Regio AG Mitte|SS12", new Style(SAARVV_SHAPE, Style.rgb(252, 184, 20), Style.WHITE));
        STYLES.put("vlexx GmbH|SS13", new Style(SAARVV_SHAPE, Style.rgb(35, 178, 75), Style.WHITE));
        STYLES.put("vlexx GmbH|SS14", new Style(SAARVV_SHAPE, Style.rgb(153, 202, 59), Style.WHITE));
        STYLES.put("DB Regio AG Mitte|SS15", new Style(SAARVV_SHAPE, Style.rgb(0, 169, 157), Style.WHITE));
        STYLES.put("vlexx GmbH|SS16", new Style(SAARVV_SHAPE, Style.rgb(0, 171, 229), Style.WHITE));
        STYLES.put("vlexx GmbH|SS17", new Style(SAARVV_SHAPE, Style.rgb(1, 72, 146), Style.WHITE));
        STYLES.put("vlexx GmbH|SS18", new Style(SAARVV_SHAPE, Style.rgb(125, 94, 158), Style.WHITE));
        STYLES.put("vlexx GmbH|SS19", new Style(SAARVV_SHAPE, Style.rgb(199, 134, 186), Style.WHITE));
        STYLES.put("DB Regio AG Mitte|SS20", new Style(SAARVV_SHAPE, Style.rgb(216, 74, 155), Style.WHITE));
    }
}
