package com.tavataan.bypass.helper;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.Uri;
import android.os.Binder;
import android.os.Bundle;
import android.provider.Settings;

/**
 * Minimal targetSdk 22 ContentProvider that mutates Samsung's Settings.System "pass_through" key
 * under its own app UID after verifying caller signature permission.
 */
public class PassThroughHelperProvider extends ContentProvider {

    public static final String METHOD_CHECK_STATUS = "check_status";
    public static final String METHOD_SET_PASS_THROUGH = "set_pass_through";
    public static final String KEY_PASS_THROUGH = "pass_through";
    private static final String SIGNATURE_PERMISSION = "com.tavataan.bypass.helper.permission.WRITE_PASS_THROUGH";

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public Bundle call(String method, String arg, Bundle extras) {
        Context context = getContext();
        Bundle result = new Bundle();
        if (context == null) {
            result.putBoolean("ok", false);
            result.putString("error_type", "IllegalStateException");
            result.putString("error_message", "Context is null");
            return result;
        }

        if (context.checkCallingPermission(SIGNATURE_PERMISSION) != PackageManager.PERMISSION_GRANTED) {
            throw new SecurityException("Caller lacks signature permission: " + SIGNATURE_PERMISSION);
        }

        long identityToken = Binder.clearCallingIdentity();
        try {
            if (METHOD_CHECK_STATUS.equals(method)) {
                boolean canWrite = Settings.System.canWrite(context);
                String currentValue = Settings.System.getString(context.getContentResolver(), KEY_PASS_THROUGH);
                result.putBoolean("ok", true);
                result.putBoolean("can_write", canWrite);
                result.putString("current_value", currentValue);
                result.putInt("target_sdk", context.getApplicationInfo().targetSdkVersion);
                return result;
            }

            if (METHOD_SET_PASS_THROUGH.equals(method)) {
                if (!"0".equals(arg) && !"1".equals(arg)) {
                    result.putBoolean("ok", false);
                    result.putString("error_type", "IllegalArgumentException");
                    result.putString("error_message", "Invalid pass_through value; only '0' or '1' allowed.");
                    return result;
                }
                if (!Settings.System.canWrite(context)) {
                    result.putBoolean("ok", false);
                    result.putBoolean("can_write", false);
                    result.putString("error_type", "SecurityException");
                    result.putString("error_message", "WRITE_SETTINGS is not granted to helper.");
                    return result;
                }

                int intVal = "1".equals(arg) ? 1 : 0;
                boolean written = Settings.System.putInt(context.getContentResolver(), KEY_PASS_THROUGH, intVal);
                String readback = Settings.System.getString(context.getContentResolver(), KEY_PASS_THROUGH);
                boolean verified = written && arg.equals(readback);

                result.putBoolean("ok", verified);
                result.putBoolean("written", written);
                result.putBoolean("can_write", true);
                result.putString("readback", readback);
                return result;
            }

            result.putBoolean("ok", false);
            result.putString("error_type", "UnsupportedOperationException");
            result.putString("error_message", "Unsupported method: " + method);
            return result;
        } catch (IllegalArgumentException | SecurityException e) {
            result.putBoolean("ok", false);
            result.putString("error_type", e.getClass().getSimpleName());
            result.putString("error_message", e.getMessage());
            return result;
        } catch (Throwable t) {
            result.putBoolean("ok", false);
            result.putString("error_type", t.getClass().getSimpleName());
            result.putString("error_message", t.getMessage());
            return result;
        } finally {
            Binder.restoreCallingIdentity(identityToken);
        }
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection, String[] selectionArgs, String sortOrder) {
        return null;
    }

    @Override
    public String getType(Uri uri) {
        return null;
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        return null;
    }

    @Override
    public int delete(Uri uri, String selection, String[] selectionArgs) {
        return 0;
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) {
        return 0;
    }
}
