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
 * Provider implementation for the Oberösterreichischer Verkehrsverbund (Upper Austria, Austria).
 * 
 * @author Andreas Schildbach
 */
public class OoevvProvider extends VaoProvider {
    private static final HttpUrl API_BASE = HttpUrl.parse("https://verkehrsauskunft.ooevv.at/hamm/");
    private static final String DEFAULT_API_CLIENT = "{\"id\":\"VAO\",\"type\":\"WEB\",\"name\":\"webapp\",\"l\":\"vs_ooevv\"}";
    private static final String WEBAPP_CONFIG_URL = "https://verkehrsauskunft.ooevv.at/webapp/config/webapp.config.json";

    public OoevvProvider() {
        this(DEFAULT_API_CLIENT, WEBAPP_CONFIG_URL);
    }

    public OoevvProvider(final String apiAuthorization) {
        this(DEFAULT_API_CLIENT, apiAuthorization);
    }

    public OoevvProvider(final String apiClient, final String apiAuthorization) {
        super(NetworkId.VOR, API_BASE, apiClient, apiAuthorization);
    }

    private static final Style.Shape OOEVV_SHAPE = Style.Shape.ROUNDED;

    static {
        STYLES.put(Character.toString(Product.HIGH_SPEED_TRAIN.code), new Style(OOEVV_SHAPE, Style.rgb(1, 1, 1), Style.WHITE));
        STYLES.put(Character.toString(Product.REGIONAL_TRAIN.code), new Style(OOEVV_SHAPE, Style.rgb(1, 1, 1), Style.WHITE));
        STYLES.put(Character.toString(Product.SUBURBAN_TRAIN.code), new Style(OOEVV_SHAPE, Style.rgb(0, 157, 221), Style.WHITE));
        STYLES.put(Character.toString(Product.SUBWAY.code), new Style(Style.Shape.RECT, Style.rgb(27, 117, 188), Style.WHITE));
        STYLES.put(Character.toString(Product.TRAM.code), new Style(OOEVV_SHAPE, Style.rgb(237, 28, 36), Style.WHITE));
        STYLES.put(Character.toString(Product.BUS.code), new Style(OOEVV_SHAPE, Style.rgb(0, 121, 58), Style.WHITE));
        STYLES.put(Character.toString(Product.ON_DEMAND.code), new Style(OOEVV_SHAPE, Style.rgb(226, 223, 42), Style.BLACK));
    }
}
