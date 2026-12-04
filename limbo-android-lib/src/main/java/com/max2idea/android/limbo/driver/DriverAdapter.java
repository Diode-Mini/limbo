/*
 * RecyclerView adapter for the driver manager screen.
 */

package com.max2idea.android.limbo.driver;

import android.content.Context;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageButton;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.radiobutton.MaterialRadioButton;
import com.limbo.emu.lib.R;

import java.util.ArrayList;
import java.util.List;

public class DriverAdapter extends RecyclerView.Adapter<DriverAdapter.ViewHolder> {

    public interface Listener {
        void onSelect(DriverStore.DriverInfo info);

        void onDelete(DriverStore.DriverInfo info);
    }

    private final Context context;
    private final Listener listener;
    private final List<DriverStore.DriverInfo> items = new ArrayList<>();
    private String selectedId;

    public DriverAdapter(Context context, List<DriverStore.DriverInfo> initial,
                         String selectedId, Listener listener) {
        this.context = context;
        this.listener = listener;
        this.selectedId = selectedId;
        items.addAll(initial);
    }

    public void reload(List<DriverStore.DriverInfo> newItems) {
        items.clear();
        items.addAll(newItems);
        notifyDataSetChanged();
    }

    public void setSelectedId(String id) {
        selectedId = id;
        notifyDataSetChanged();
    }

    @NonNull
    @Override
    public ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        View view = LayoutInflater.from(context)
                .inflate(R.layout.item_driver, parent, false);
        return new ViewHolder(view);
    }

    @Override
    public void onBindViewHolder(@NonNull ViewHolder holder, int position) {
        DriverStore.DriverInfo info = items.get(position);

        holder.name.setText(info.name);
        holder.version.setText(info.version);
        holder.description.setText(info.description);
        holder.radio.setChecked(info.id.equals(selectedId));
        holder.delete.setVisibility(info.removable ? View.VISIBLE : View.GONE);

        holder.delete.setOnClickListener(v -> listener.onDelete(info));
        holder.itemView.setOnClickListener(v -> listener.onSelect(info));

        /* Entries that cannot feed vmvga stay visible for reference but are
         * dimmed so the restriction is obvious before tapping them. */
        holder.itemView.setAlpha(info.usableForVmvga ? 1.0f : 0.5f);
    }

    @Override
    public int getItemCount() {
        return items.size();
    }

    static class ViewHolder extends RecyclerView.ViewHolder {
        final TextView name;
        final TextView version;
        final TextView description;
        final MaterialRadioButton radio;
        final ImageButton delete;

        ViewHolder(@NonNull View itemView) {
            super(itemView);
            name = itemView.findViewById(R.id.driver_name);
            version = itemView.findViewById(R.id.driver_version);
            description = itemView.findViewById(R.id.driver_description);
            radio = itemView.findViewById(R.id.driver_radio);
            delete = itemView.findViewById(R.id.driver_delete);
        }
    }
}
