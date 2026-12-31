package org.schabi.newpipe.download;

import static org.schabi.newpipe.extractor.stream.DeliveryMethod.PROGRESSIVE_HTTP;
import static org.schabi.newpipe.util.ListHelper.getStreamsOfSpecifiedDelivery;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Environment;
import android.os.IBinder;
import android.util.Log;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.collection.SparseArrayCompat;
import androidx.preference.PreferenceManager;

import org.schabi.newpipe.R;
import org.schabi.newpipe.extractor.MediaFormat;
import org.schabi.newpipe.extractor.NewPipe;
import org.schabi.newpipe.extractor.localization.Localization;
import org.schabi.newpipe.extractor.stream.AudioStream;
import org.schabi.newpipe.extractor.stream.Stream;
import org.schabi.newpipe.extractor.stream.StreamInfo;
import org.schabi.newpipe.extractor.stream.SubtitlesStream;
import org.schabi.newpipe.extractor.stream.VideoStream;
import org.schabi.newpipe.learning.SubtitleRepository;
import org.schabi.newpipe.settings.NewPipeSettings;
import org.schabi.newpipe.streams.io.StoredDirectoryHelper;
import org.schabi.newpipe.streams.io.StoredFileHelper;
import org.schabi.newpipe.util.AudioTrackAdapter.AudioTracksWrapper;
import org.schabi.newpipe.util.FilenameUtils;
import org.schabi.newpipe.util.ListHelper;
import org.schabi.newpipe.util.SecondaryStreamHelper;
import org.schabi.newpipe.util.StreamItemAdapter.StreamInfoWrapper;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import us.shandian.giga.get.MissionRecoveryInfo;
import us.shandian.giga.postprocessing.Postprocessing;
import us.shandian.giga.service.DownloadManager;
import us.shandian.giga.service.DownloadManagerService;
import us.shandian.giga.service.DownloadManagerService.DownloadManagerBinder;
import us.shandian.giga.service.MissionState;

/**
 * Starts a download with the same default choices as {@link DownloadDialog} without showing
 * the dialog, used by the "Download" action of list item menus.
 */
public final class DefaultDownloadHelper {
    private static final String TAG = "DefaultDownloadHelper";

    private static final String TYPE_VIDEO = "video";
    private static final String TYPE_AUDIO = "audio";
    private static final String TYPE_SUBTITLE = "subtitle";

    private DefaultDownloadHelper() {
    }

    public static void startDefaultDownload(@NonNull final Context context,
                                            @NonNull final StreamInfo info) {
        final Context appContext = context.getApplicationContext();
        final SharedPreferences prefs =
                PreferenceManager.getDefaultSharedPreferences(appContext);

        final List<AudioStream> audioStreams = getStreamsOfSpecifiedDelivery(
                info.getAudioStreams(), PROGRESSIVE_HTTP);
        final List<List<AudioStream>> groupedAudioStreams =
                ListHelper.getGroupedAudioStreams(appContext, audioStreams);
        final AudioTracksWrapper wrappedAudioTracks =
                new AudioTracksWrapper(groupedAudioStreams, appContext);
        final int selectedAudioTrackIndex =
                ListHelper.getDefaultAudioTrackGroup(appContext, groupedAudioStreams);
        final List<AudioStream> selectedAudioTrackStreams =
                selectedAudioTrackIndex >= 0 && selectedAudioTrackIndex < wrappedAudioTracks.size()
                        ? wrappedAudioTracks.getTracksList().get(selectedAudioTrackIndex)
                        .getStreamsList()
                        : List.of();

        final List<VideoStream> videoStreams = ListHelper.getSortedStreamVideosList(
                appContext,
                getStreamsOfSpecifiedDelivery(info.getVideoStreams(), PROGRESSIVE_HTTP),
                getStreamsOfSpecifiedDelivery(info.getVideoOnlyStreams(), PROGRESSIVE_HTTP),
                false,
                wrappedAudioTracks.size() > 1);
        final StreamInfoWrapper<VideoStream> wrappedVideoStreams =
                new StreamInfoWrapper<>(videoStreams, appContext);
        final List<SubtitlesStream> subtitleStreams = getStreamsOfSpecifiedDelivery(
                info.getSubtitles(), PROGRESSIVE_HTTP);
        final StreamInfoWrapper<SubtitlesStream> wrappedSubtitleStreams =
                new StreamInfoWrapper<>(subtitleStreams, appContext);

        final int selectedVideoIndex =
                ListHelper.getDefaultResolutionIndex(appContext, videoStreams);
        final int selectedAudioIndex =
                ListHelper.getDefaultAudioFormat(appContext, selectedAudioTrackStreams);
        final int selectedSubtitleIndex = getSubtitleIndex(subtitleStreams);

        final boolean hasVideo = !videoStreams.isEmpty();
        final boolean hasAudio = !selectedAudioTrackStreams.isEmpty();
        final boolean hasSubtitle = !subtitleStreams.isEmpty();
        if (!hasVideo && !hasAudio && !hasSubtitle) {
            Toast.makeText(context, R.string.no_streams_available_download,
                    Toast.LENGTH_SHORT).show();
            return;
        }

        final String defaultMedia = prefs.getString(
                context.getString(R.string.last_used_download_type),
                context.getString(R.string.last_download_type_video_key));
        final String type;
        if (hasVideo && defaultMedia.equals(
                context.getString(R.string.last_download_type_video_key))) {
            type = TYPE_VIDEO;
        } else if (hasAudio && defaultMedia.equals(
                context.getString(R.string.last_download_type_audio_key))) {
            type = TYPE_AUDIO;
        } else if (hasSubtitle && defaultMedia.equals(
                context.getString(R.string.last_download_type_subtitle_key))) {
            type = TYPE_SUBTITLE;
        } else if (hasVideo) {
            type = TYPE_VIDEO;
        } else if (hasAudio) {
            type = TYPE_AUDIO;
        } else {
            type = TYPE_SUBTITLE;
        }

        final Intent serviceIntent = new Intent(appContext, DownloadManagerService.class);
        appContext.startService(serviceIntent);
        appContext.bindService(serviceIntent, new ServiceConnection() {
            @Override
            public void onServiceConnected(final ComponentName name, final IBinder service) {
                try {
                    startWithBinder(context, appContext, prefs, info, type,
                            (DownloadManagerBinder) service,
                            selectedAudioTrackStreams, videoStreams, wrappedVideoStreams,
                            subtitleStreams, wrappedSubtitleStreams,
                            selectedVideoIndex, selectedAudioIndex, selectedSubtitleIndex);
                } finally {
                    appContext.unbindService(this);
                }
            }

            @Override
            public void onServiceDisconnected(final ComponentName name) {
                // nothing to do
            }
        }, Context.BIND_AUTO_CREATE);
    }

    private static void startWithBinder(final Context context,
                                        final Context appContext,
                                        final SharedPreferences prefs,
                                        final StreamInfo info,
                                        final String type,
                                        final DownloadManagerBinder mgr,
                                        final List<AudioStream> audioStreams,
                                        final List<VideoStream> videoStreams,
                                        final StreamInfoWrapper<VideoStream> wrappedVideoStreams,
                                        final List<SubtitlesStream> subtitleStreams,
                                        final StreamInfoWrapper<SubtitlesStream>
                                                wrappedSubtitleStreams,
                                        final int selectedVideoIndex,
                                        final int selectedAudioIndex,
                                        final int selectedSubtitleIndex) {
        final StoredDirectoryHelper mainStorageVideo = DownloadDialog.createChannelStorage(
                context, info, Environment.DIRECTORY_MOVIES,
                DownloadManager.TAG_VIDEO, mgr.getMainStorageVideo());
        final StoredDirectoryHelper mainStorageAudio = DownloadDialog.createChannelStorage(
                context, info, Environment.DIRECTORY_MUSIC,
                DownloadManager.TAG_AUDIO, mgr.getMainStorageAudio());

        final StoredDirectoryHelper mainStorage;
        final MediaFormat format;
        final String selectedMediaType;
        final Stream selectedStream;
        final long size;
        final char kind;
        String filenameTmp = FilenameUtils.createFilename(context, info.getName()) + ".";
        final String mimeTmp;

        if (TYPE_AUDIO.equals(type)) {
            selectedMediaType = context.getString(R.string.last_download_type_audio_key);
            mainStorage = mainStorageAudio;
            selectedStream = audioStreams.get(selectedAudioIndex);
            format = selectedStream.getFormat();
            size = 0;
            kind = 'a';
            if (format == MediaFormat.WEBMA_OPUS) {
                mimeTmp = "audio/ogg";
                filenameTmp += "opus";
            } else if (format != null) {
                mimeTmp = format.mimeType;
                filenameTmp += format.getSuffix();
            } else {
                mimeTmp = StoredFileHelper.DEFAULT_MIME;
            }
        } else if (TYPE_VIDEO.equals(type)) {
            selectedMediaType = context.getString(R.string.last_download_type_video_key);
            mainStorage = mainStorageVideo;
            selectedStream = videoStreams.get(selectedVideoIndex);
            format = selectedStream.getFormat();
            size = wrappedVideoStreams.getSizeInBytes(selectedVideoIndex);
            kind = 'v';
            if (format != null) {
                mimeTmp = format.mimeType;
                filenameTmp += format.getSuffix();
            } else {
                mimeTmp = StoredFileHelper.DEFAULT_MIME;
            }
        } else {
            selectedMediaType = context.getString(R.string.last_download_type_subtitle_key);
            mainStorage = mainStorageVideo;
            selectedStream = subtitleStreams.get(selectedSubtitleIndex);
            format = selectedStream.getFormat();
            size = wrappedSubtitleStreams.getSizeInBytes(selectedSubtitleIndex);
            kind = 's';
            if (format != null) {
                mimeTmp = format.mimeType;
                if (format == MediaFormat.TTML) {
                    filenameTmp += MediaFormat.SRT.getSuffix();
                } else {
                    filenameTmp += format.getSuffix();
                }
            } else {
                mimeTmp = StoredFileHelper.DEFAULT_MIME;
            }
        }

        if (mainStorage == null
                || mainStorage.isDirect() == NewPipeSettings.useStorageAccessFramework(context)
                || mainStorage.isInvalidSafStorage()) {
            Toast.makeText(context, R.string.no_dir_yet, Toast.LENGTH_LONG).show();
            return;
        }

        if (size > 0 && mainStorage.getFreeStorageSpace() <= size) {
            Toast.makeText(context, R.string.error_insufficient_storage,
                    Toast.LENGTH_LONG).show();
            return;
        }

        final DownloadManager downloadManager = mgr.getDownloadManager();
        final Uri targetFile = mainStorage.findFile(filenameTmp);
        StoredFileHelper storage;
        try {
            if (targetFile == null) {
                storage = new StoredFileHelper(mainStorage.getUri(), filenameTmp, mimeTmp,
                        mainStorage.getTag());
            } else {
                storage = new StoredFileHelper(context, mainStorage.getUri(), targetFile,
                        mainStorage.getTag());
            }
        } catch (final Exception e) {
            Log.e(TAG, "Unable to resolve download storage", e);
            Toast.makeText(context, R.string.general_error, Toast.LENGTH_LONG).show();
            return;
        }

        final MissionState state = downloadManager.checkForExistingMission(storage);
        switch (state) {
            case Finished:
                Toast.makeText(context, R.string.overwrite_finished_warning,
                        Toast.LENGTH_SHORT).show();
                return;
            case Pending:
                Toast.makeText(context, R.string.download_already_pending,
                        Toast.LENGTH_SHORT).show();
                return;
            case PendingRunning:
                Toast.makeText(context, R.string.download_already_running,
                        Toast.LENGTH_SHORT).show();
                return;
            case None:
            default:
                break;
        }

        if (targetFile == null) {
            if (!mainStorage.mkdirs()) {
                Toast.makeText(context, R.string.error_path_creation,
                        Toast.LENGTH_LONG).show();
                return;
            }
            storage = mainStorage.createFile(filenameTmp, mimeTmp);
        } else {
            storage = mainStorage.createUniqueFile(filenameTmp, mimeTmp);
        }
        if (storage == null || !storage.canWrite()) {
            Toast.makeText(context, R.string.error_file_creation,
                    Toast.LENGTH_LONG).show();
            return;
        }

        try {
            if (storage.length() > 0) {
                storage.truncate();
            }
        } catch (final IOException e) {
            Log.e(TAG, "Failed to truncate the file", e);
            Toast.makeText(context, R.string.overwrite_failed, Toast.LENGTH_LONG).show();
            return;
        }

        Stream secondaryStream = null;
        final char streamKind = kind;
        int threads = prefs.getInt(context.getString(R.string.default_download_threads), 3);
        String psName = null;
        String[] psArgs = null;
        long nearLength = 0;

        if (streamKind == 'a') {
            if (format == MediaFormat.M4A) {
                psName = Postprocessing.ALGORITHM_M4A_NO_DASH;
            } else if (format == MediaFormat.WEBMA_OPUS) {
                psName = Postprocessing.ALGORITHM_OGG_FROM_WEBM_DEMUXER;
            }
        } else if (streamKind == 'v') {
            final SparseArrayCompat<SecondaryStreamHelper<AudioStream>> secondaryStreams =
                    new SparseArrayCompat<>(4);
            for (int i = 0; i < videoStreams.size(); i++) {
                final VideoStream videoStream = videoStreams.get(i);
                if (!videoStream.isVideoOnly()) {
                    continue;
                }
                final AudioStream audioStream = SecondaryStreamHelper.getAudioStreamFor(
                        context, audioStreams, videoStream);
                if (audioStream != null) {
                    secondaryStreams.append(i, new SecondaryStreamHelper<>(
                            new StreamInfoWrapper<>(audioStreams, context), audioStream));
                }
            }
            final SecondaryStreamHelper<AudioStream> secondary =
                    secondaryStreams.get(selectedVideoIndex);
            if (secondary != null) {
                secondaryStream = secondary.getStream();
                if (format == MediaFormat.MPEG_4) {
                    psName = Postprocessing.ALGORITHM_MP4_FROM_DASH_MUXER;
                } else {
                    psName = Postprocessing.ALGORITHM_WEBM_MUXER;
                }
                final long videoSize = wrappedVideoStreams.getSizeInBytes(
                        (VideoStream) selectedStream);
                if (secondary.getSizeInBytes() > 0 && videoSize > 0) {
                    nearLength = secondary.getSizeInBytes() + videoSize;
                }
            }
        } else {
            threads = 1;
            if (format == MediaFormat.TTML) {
                psName = Postprocessing.ALGORITHM_TTML_CONVERTER;
                psArgs = new String[]{format.getSuffix(), "false"};
            }
        }

        final String[] urls;
        final List<MissionRecoveryInfo> recoveryInfo;
        if (secondaryStream == null) {
            urls = new String[]{selectedStream.getContent()};
            recoveryInfo = List.of(new MissionRecoveryInfo(selectedStream));
        } else {
            if (secondaryStream.getDeliveryMethod() != PROGRESSIVE_HTTP) {
                Log.e(TAG, "Unsupported stream delivery format: "
                        + secondaryStream.getDeliveryMethod());
                Toast.makeText(context, R.string.general_error, Toast.LENGTH_LONG).show();
                return;
            }
            urls = new String[]{selectedStream.getContent(), secondaryStream.getContent()};
            recoveryInfo = List.of(
                    new MissionRecoveryInfo(selectedStream),
                    new MissionRecoveryInfo(secondaryStream));
        }

        DownloadManagerService.startMission(appContext, urls, storage, streamKind, threads,
                info, psName, psArgs, nearLength, new ArrayList<>(recoveryInfo));
        if (streamKind == 'v') {
            SubtitleRepository.cache(appContext, info, null);
        }

        prefs.edit().putString(context.getString(R.string.last_used_download_type),
                selectedMediaType).apply();

        Toast.makeText(context, context.getString(R.string.download_has_started),
                Toast.LENGTH_SHORT).show();
    }

    private static int getSubtitleIndex(final List<SubtitlesStream> streams) {
        final Localization preferredLocalization = NewPipe.getPreferredLocalization();

        int candidate = 0;
        for (int i = 0; i < streams.size(); i++) {
            final Locale streamLocale = streams.get(i).getLocale();
            final boolean languageEquals = streamLocale.getLanguage() != null
                    && preferredLocalization.getLanguageCode() != null
                    && streamLocale.getLanguage()
                    .equals(new Locale(preferredLocalization.getLanguageCode()).getLanguage());
            final boolean countryEquals = streamLocale.getCountry() != null
                    && streamLocale.getCountry().equals(preferredLocalization.getCountryCode());
            if (languageEquals) {
                if (countryEquals) {
                    return i;
                }
                candidate = i;
            }
        }
        return candidate;
    }
}
