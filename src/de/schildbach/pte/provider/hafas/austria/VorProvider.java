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

package de.schildbach.pte.provider.hafas.austria;

import de.schildbach.pte.NetworkId;
import de.schildbach.pte.dto.Product;
import de.schildbach.pte.dto.Style;

import okhttp3.HttpUrl;

/**
 * Provider implementation for the Verkehrsverbund Ost-Region (Vienna, Lower Austria and Burgenland, Austria).
 */
public class VorProvider extends VaoProvider {
    private static final HttpUrl API_BASE = HttpUrl.parse("https://anachb.vor.at/hamm/");
    private static final String DEFAULT_API_CLIENT = "{\"id\":\"HAFAS\",\"type\":\"WEB\",\"name\":\"Routenplaner VOR AnachB\",\"l\":\"vs_anachb\"}";
    private static final String WEBAPP_CONFIG_URL = "https://anachb.vor.at/webcomponent/config/webapp.config.json\n";

    public VorProvider() {
        this(DEFAULT_API_CLIENT, WEBAPP_CONFIG_URL);
    }

    public VorProvider(final String apiAuthorization) {
        this(DEFAULT_API_CLIENT, apiAuthorization);
    }

    public VorProvider(final String apiClient, final String apiAuthorization) {
        super(NetworkId.VOR, API_BASE, apiClient, apiAuthorization);
    }

    private static final Style.Shape VOR_SHAPE = Style.Shape.ROUNDED;

    static {
        STYLES.put(Character.toString(Product.HIGH_SPEED_TRAIN.code), new Style(VOR_SHAPE, Style.rgb(0, 0, 0), Style.WHITE));
        STYLES.put(Character.toString(Product.REGIONAL_TRAIN.code), new Style(VOR_SHAPE, Style.rgb(0, 0, 0), Style.WHITE));
        STYLES.put(Character.toString(Product.SUBURBAN_TRAIN.code), new Style(VOR_SHAPE, Style.rgb(0, 151, 212), Style.WHITE));
        STYLES.put(Character.toString(Product.SUBWAY.code), new Style(Style.Shape.RECT, Style.rgb(14, 113, 180), Style.WHITE));
        STYLES.put(Character.toString(Product.TRAM.code), new Style(VOR_SHAPE, Style.rgb(226, 0, 26), Style.WHITE));
        STYLES.put(Character.toString(Product.BUS.code), new Style(VOR_SHAPE, Style.rgb(0, 109, 43), Style.WHITE));
        STYLES.put(Character.toString(Product.ON_DEMAND.code), new Style(VOR_SHAPE, Style.rgb(150, 191, 13), Style.BLACK));

        // Wien
        STYLES.put("SS1", new Style(Style.Shape.ROUNDED, Style.parseColor("#1e5cb3"), Style.WHITE));
        STYLES.put("SS2", new Style(Style.Shape.ROUNDED, Style.parseColor("#59c594"), Style.WHITE));
        STYLES.put("SS3", new Style(Style.Shape.ROUNDED, Style.parseColor("#c8154c"), Style.WHITE));
        STYLES.put("SS7", new Style(Style.Shape.ROUNDED, Style.parseColor("#dc35a3"), Style.WHITE));
        STYLES.put("SS40", new Style(Style.Shape.ROUNDED, Style.parseColor("#f24d3e"), Style.WHITE));
        STYLES.put("SS45", new Style(Style.Shape.ROUNDED, Style.parseColor("#0f8572"), Style.WHITE));
        STYLES.put("SS50", new Style(Style.Shape.ROUNDED, Style.parseColor("#34b6e5"), Style.WHITE));
        STYLES.put("SS60", new Style(Style.Shape.ROUNDED, Style.parseColor("#82b429"), Style.WHITE));
        STYLES.put("SS80", new Style(Style.Shape.ROUNDED, Style.parseColor("#e96619"), Style.WHITE));

        STYLES.put("UU1", new Style(Style.Shape.RECT, Style.parseColor("#c6292a"), Style.WHITE));
        STYLES.put("UU2", new Style(Style.Shape.RECT, Style.parseColor("#a82783"), Style.WHITE));
        STYLES.put("UU3", new Style(Style.Shape.RECT, Style.parseColor("#f39315"), Style.WHITE));
        STYLES.put("UU4", new Style(Style.Shape.RECT, Style.parseColor("#23a740"), Style.WHITE));
        STYLES.put("UU6", new Style(Style.Shape.RECT, Style.parseColor("#be762c"), Style.WHITE));
    }
}
