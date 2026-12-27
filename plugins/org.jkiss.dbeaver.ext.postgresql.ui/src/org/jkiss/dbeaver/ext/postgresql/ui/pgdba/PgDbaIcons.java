/*
 * DBeaver - Universal Database Manager
 * Copyright (C) 2010-2026 DBeaver Corp and others
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package org.jkiss.dbeaver.ext.postgresql.ui.pgdba;

import org.eclipse.core.runtime.FileLocator;
import org.eclipse.core.runtime.Path;
import org.eclipse.core.runtime.Platform;
import org.eclipse.jface.resource.ImageDescriptor;
import org.osgi.framework.Bundle;
import org.jkiss.code.NotNull;

import java.net.URL;

/**
 * Icon lookup for PG DBA UI (bundled svg with a safe fallback).
 */
public final class PgDbaIcons {

    private PgDbaIcons() {
    }

    @NotNull
    public static ImageDescriptor getDashboardIcon() {
        Bundle bundle = Platform.getBundle(PgDbaConstants.PLUGIN_ID);
        if (bundle != null) {
            URL url = FileLocator.find(bundle, new Path("icons/pg_dba.svg"), null);
            if (url != null) {
                ImageDescriptor descriptor = ImageDescriptor.createFromURL(url);
                if (descriptor != null) {
                    return descriptor;
                }
            }
            URL png = FileLocator.find(bundle, new Path("icons/pg_dba.png"), null);
            if (png != null) {
                ImageDescriptor descriptor = ImageDescriptor.createFromURL(png);
                if (descriptor != null) {
                    return descriptor;
                }
            }
        }
        return ImageDescriptor.getMissingImageDescriptor();
    }
}
