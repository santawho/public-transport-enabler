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
 * Provider implementation for the Verkehrsverbund Tirol (Tyrol, Austria).
 * 
 * @author Andreas Schildbach
 */
public class VvtProvider extends VaoProvider {
    private static final HttpUrl API_BASE = HttpUrl.parse("https://smartride.vvt.at/hamm/");
    private static final String DEFAULT_API_CLIENT = "{\"id\":\"HAFAS\",\"type\":\"WEB\",\"name\":\"VVT Routenplaner\",\"l\":\"vs_vvt\"}";
    private static final String WEBAPP_CONFIG_URL = "https://smartride.vvt.at/webcomponent/config/webapp.config.json";

    public VvtProvider() {
        this(DEFAULT_API_CLIENT, WEBAPP_CONFIG_URL);
    }

    public VvtProvider(final String apiAuthorization) {
        this(DEFAULT_API_CLIENT, apiAuthorization);
    }

    public VvtProvider(final String apiClient, final String apiAuthorization) {
        super(NetworkId.VVT, API_BASE, apiClient, apiAuthorization);
    }

    private static final Style.Shape VVT_SHAPE = Style.Shape.ROUNDED;

    static {
        STYLES.put(Character.toString(Product.HIGH_SPEED_TRAIN.code), new Style(VVT_SHAPE, Style.rgb(80, 80, 80), Style.WHITE));
        STYLES.put(Character.toString(Product.REGIONAL_TRAIN.code), new Style(VVT_SHAPE, Style.rgb(0, 0, 0), Style.WHITE));
        STYLES.put(Character.toString(Product.SUBURBAN_TRAIN.code), new Style(VVT_SHAPE, Style.rgb(10, 155, 216), Style.WHITE));
        STYLES.put(Character.toString(Product.SUBWAY.code), new Style(Style.Shape.RECT, Style.rgb(28, 117, 187), Style.WHITE));
        STYLES.put(Character.toString(Product.TRAM.code), new Style(VVT_SHAPE, Style.rgb(160, 7, 45), Style.WHITE));
        STYLES.put(Character.toString(Product.BUS.code), new Style(VVT_SHAPE, Style.rgb(0, 163, 212), Style.WHITE));
        STYLES.put(Character.toString(Product.ON_DEMAND.code), new Style(VVT_SHAPE, Style.rgb(252, 214, 0), Style.WHITE));
    }
}
